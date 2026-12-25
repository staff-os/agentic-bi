package io.staffos.modeling;

import io.staffos.modeling.DatasetSpec.Calc;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.Group;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Publishing rules for calculated and group fields: the expression translates, limits, the role,
 * sensitivity, and that a field a published metric aggregates keeps its expression.
 */
final class CalcChecks {
    /** Calculated fields (group fields included) one dataset may have. */
    static final int MAX_FIELDS = 50;

    /** Groups of one group field (values mode). */
    static final int MAX_GROUPS = 50;

    /** Values of one group. */
    static final int MAX_GROUP_VALUES = 500;

    /** Boundaries of one group field (ranges mode). */
    static final int MAX_BREAKS = 20;

    private CalcChecks() {}

    static void check(
            DatasetSpec spec, @Nullable DatasetSpec previous, String dialect, List<Issue> out) {
        List<FieldSpec> calculated = spec.fields().stream().filter(FieldSpec::calculated).toList();
        if (calculated.size() > MAX_FIELDS) {
            out.add(Issue.error("dataset", "每个数据集最多 " + MAX_FIELDS + " 个计算字段（含分组字段）"));
        }
        for (FieldSpec f : calculated) {
            String target = "field:" + f.key();
            Calc calc = Objects.requireNonNull(f.calc());
            if (f.role() != SemanticType.DIMENSION && f.role() != SemanticType.MEASURE) {
                out.add(Issue.error(target, "计算字段只能作为维度或度量，不能作为时间字段或标识"));
                continue;
            }
            if (calc.group()) {
                group(f, calc, target, out);
            }
            try {
                CalcSql.Rendered r = CalcSql.render(spec, f, dialect);
                if (f.sensitivity() < r.sensitivity()) {
                    out.add(
                            Issue.warning(
                                    target,
                                    "引用的字段敏感级别更高，发布后「"
                                            + f.name()
                                            + "」按级别 "
                                            + r.sensitivity()
                                            + " 处理"));
                }
            } catch (CalcExpression.CalcError e) {
                out.add(Issue.error(target, f.name() + "：" + e.describe()));
            }
            if (previous != null) {
                locked(f, calc, previous, target, out);
            }
        }
    }

    private static void group(FieldSpec f, Calc calc, String target, List<Issue> out) {
        if (f.role() != SemanticType.DIMENSION) {
            out.add(Issue.error(target, "分组字段只能作为维度"));
        }
        Set<String> names = new HashSet<>();
        for (Group g : calc.groups()) {
            if (g.name().isBlank()) {
                out.add(Issue.error(target, "分组名称不能为空"));
            } else if (!names.add(g.name())) {
                out.add(Issue.error(target, "分组名称「" + g.name() + "」重复"));
            }
        }
        if ("ranges".equals(calc.mode())) {
            List<Double> breaks = calc.breaks();
            if (breaks.isEmpty() || breaks.size() > MAX_BREAKS) {
                out.add(Issue.error(target, "按区间分组需要 1–" + MAX_BREAKS + " 个分界点"));
            }
            for (int i = 1; i < breaks.size(); i++) {
                if (breaks.get(i) <= breaks.get(i - 1)) {
                    out.add(Issue.error(target, "分界点必须从小到大排列且不能重复"));
                    break;
                }
            }
            return;
        }
        if (calc.groups().size() > MAX_GROUPS) {
            out.add(Issue.error(target, "按取值分组最多 " + MAX_GROUPS + " 组"));
        }
        Set<String> seen = new HashSet<>();
        for (Group g : calc.groups()) {
            if (g.values().isEmpty()) {
                out.add(Issue.error(target, "分组「" + g.name() + "」没有取值"));
            }
            if (g.values().size() > MAX_GROUP_VALUES) {
                out.add(Issue.error(target, "分组「" + g.name() + "」最多 " + MAX_GROUP_VALUES + " 个取值"));
            }
            for (String v : g.values()) {
                if (!seen.add(v)) {
                    out.add(Issue.error(target, "取值「" + v + "」出现在多个分组中"));
                }
            }
        }
    }

    /** A published metric's field keeps its expression: its caliber is fixed once published. */
    private static void locked(
            FieldSpec f, Calc calc, DatasetSpec previous, String target, List<Issue> out) {
        FieldSpec before = previous.field(f.key()).orElse(null);
        if (before == null || Objects.equals(before.calc(), calc)) {
            return;
        }
        if (SpecCompiler.usedByMetrics(previous, f.key())) {
            out.add(
                    Issue.error(
                            target,
                            "已发布的指标使用了「" + f.name() + "」，它的表达式不能再修改。需要新的算法请新建计算字段和指标，或在指标详情中修改口径"));
        } else if (f.role() == SemanticType.DIMENSION) {
            out.add(Issue.warning(target, "「" + f.name() + "」的表达式已修改，发布后它的维度取值会变化"));
        }
    }
}

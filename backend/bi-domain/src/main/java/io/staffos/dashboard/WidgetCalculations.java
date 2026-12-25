package io.staffos.dashboard;

import io.staffos.analysis.AnalysisCalculations;
import io.staffos.analysis.AnalysisLayout;
import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.common.BiException;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 看板组件从分析带入的计算字段。计算由 {@link AnalysisCalculations} 完成，这里只判断能否使用。 */
final class WidgetCalculations {
    private static final Set<String> LINES = Set.of("running", "moving");

    private WidgetCalculations() {}

    /**
     * 本次取数可用的计算字段。
     *
     * @param calculations 可以计算的字段
     * @param notices 不能计算的字段及原因，供页面、导出和订阅展示
     */
    record Usable(List<Calculation> calculations, List<String> notices) {}

    static void validate(Widget w, String field) {
        if (w.calculations().isEmpty()) {
            return;
        }
        SemanticQuery q = w.query();
        if (q == null) {
            throw DashboardRules.invalid(field, "计算字段不能在指标卡或文本组件中展示");
        }
        String problem = problem(w, q);
        if (problem != null) {
            throw DashboardRules.invalid(field, problem);
        }
        Integer limit = q.limit();
        if (limit != null && limit > AnalysisCalculations.PAGE_ROWS) {
            throw DashboardRules.invalid(
                    field, "含计算字段的组件最多 " + AnalysisCalculations.PAGE_ROWS + " 行");
        }
        // 带别名的引用在结果中换了列名，计算字段无法对应，因此不算作已选。
        var metrics =
                q.metrics().stream().filter(m -> m.alias() == null).map(m -> m.metric()).toList();
        try {
            AnalysisCalculations.validate(w.calculations(), metrics, groups(q), q.having() != null);
        } catch (BiException e) {
            throw DashboardRules.invalid(field, e.getMessage());
        }
    }

    /** 图表只能画出部分计算字段，规则与页面的 {@code calculationCharts.ts} 相同。 */
    private static @Nullable String problem(Widget w, SemanticQuery q) {
        List<String> dimensions = q.dimensions().stream().map(d -> d.dimension()).toList();
        TimeSpec time = q.time();
        boolean split = time != null && time.grain() != null;
        return switch (w.kind()) {
            case DashboardSpec.TABLE, DashboardSpec.PIVOT -> null;
            case DashboardSpec.LINE -> {
                // 累计和移动平均按行的先后计算，折线必须按时间升序，且每条线自成一组。
                boolean ordered =
                        split
                                && !q.orderBy().isEmpty()
                                && AnalysisLayout.PERIOD.equals(q.orderBy().getFirst().field())
                                && !q.orderBy().getFirst().desc();
                boolean drawn =
                        w.calculations().stream()
                                .anyMatch(c -> LINES.contains(c.op()) && c.by().equals(dimensions));
                yield ordered && drawn ? null : "折线图中的计算字段需要包含按时间升序计算的累计或移动平均，拆分维度时按同一维度分组";
            }
            case DashboardSpec.BAR -> {
                boolean ranked =
                        w.calculations().stream()
                                .anyMatch(c -> "rank".equals(c.op()) && c.by().isEmpty());
                yield ranked && dimensions.size() == 1 && !split
                        ? null
                        : "柱状图中的计算字段需要包含不分组的降序排名，并且只有 1 个维度";
            }
            default -> "计算字段不能在指标卡或文本组件中展示";
        };
    }

    /**
     * 按实际执行的查询筛出可用字段。下钻会换掉维度，脱敏后的取值会把不同分组合并，两种情况都不能计算。
     *
     * @param w 组件
     * @param q 已套用筛选和下钻的查询
     * @param masked 对查看人脱敏的结果列
     * @param model 语义模型，用于显示维度名称
     */
    static Usable usable(Widget w, SemanticQuery q, Set<String> masked, SemanticModel model) {
        Set<String> shown = groups(q);
        List<Calculation> kept = new ArrayList<>();
        List<String> notices = new ArrayList<>();
        for (Calculation c : w.calculations()) {
            List<String> gone = c.by().stream().filter(k -> !shown.contains(k)).toList();
            List<String> hidden = c.by().stream().filter(masked::contains).toList();
            if (!gone.isEmpty()) {
                notices.add(
                        "下钻后不再按" + names(gone, model) + "展示，计算字段「" + c.label() + "」暂不显示，返回上一层后恢复");
            } else if (!hidden.isEmpty()) {
                notices.add(names(hidden, model) + "对你脱敏，不能用于分组，计算字段「" + c.label() + "」不显示");
            } else {
                kept.add(c);
            }
        }
        return new Usable(kept, notices);
    }

    private static Set<String> groups(SemanticQuery q) {
        Set<String> out = new LinkedHashSet<>();
        q.dimensions().stream()
                .filter(d -> d.alias() == null && d.level() == null)
                .forEach(d -> out.add(d.dimension()));
        TimeSpec time = q.time();
        if (time != null && time.grain() != null && time.compare().isEmpty()) {
            out.add(AnalysisLayout.PERIOD);
        }
        return out;
    }

    private static String names(List<String> keys, SemanticModel model) {
        return keys.stream()
                .map(k -> "「" + model.dimension(k).map(d -> d.name()).orElse(k) + "」")
                .collect(Collectors.joining("、"));
    }
}

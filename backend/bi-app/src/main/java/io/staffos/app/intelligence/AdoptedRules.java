package io.staffos.app.intelligence;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.jdbc.CaseExpressionWriter;
import io.staffos.datasource.jdbc.CaseExpressionWriter.UnsupportedRule;
import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleGroup;
import io.staffos.datasource.jdbc.QueryRuleExtractor.ExtractionResult;
import io.staffos.modeling.CalcExpression.CalcError;
import io.staffos.modeling.CalcSql;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.Calc;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.SpecCompiler;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 把抽取到的 {@code CASE WHEN} 规则加入草稿，作为可以计算和发布的计算字段。 */
final class AdoptedRules {
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    private AdoptedRules() {}

    /**
     * 加入一条规则，不能写成计算字段时抛出 {@link UnsupportedRule}。
     *
     * @param replaces 同名字段是否由之前采纳的规则产生；只有这种字段可以更新，并保留名称、角色和维度
     * @param dimensions 已被占用的语义维度标识
     */
    static DatasetSpec add(
            DatasetSpec draft,
            CaseRuleGroup rule,
            ExtractionResult source,
            DataSourceType type,
            boolean replaces,
            Set<String> dimensions) {
        String key = rule.targetAlias();
        if (!KEY.matcher(key).matches()) {
            throw new UnsupportedRule("别名需要以字母开头，只含字母、数字和下划线");
        }
        FieldSpec before = draft.field(key).orElse(null);
        if (before != null && !(before.calculated() && replaces)) {
            throw new UnsupportedRule("草稿中已有同名字段，请在 SQL 中换一个别名");
        }
        String expression =
                CaseExpressionWriter.write(
                        source, key, (table, column) -> fieldOf(draft, table, column));
        FieldSpec trial =
                field(draft, rule, expression, SemanticType.DIMENSION, 0, "VARCHAR", before);
        CalcSql.Rendered rendered;
        try {
            rendered = CalcSql.render(draft.withField(trial), trial, SpecCompiler.dialect(type));
        } catch (CalcError e) {
            throw new UnsupportedRule(e.describe());
        }
        boolean number = rendered.type() == CalcSql.Type.NUMBER;
        SemanticType role =
                before != null && (number || before.role() == SemanticType.DIMENSION)
                        ? before.role()
                        : number ? SemanticType.MEASURE : SemanticType.DIMENSION;
        FieldSpec next =
                field(
                        draft,
                        rule,
                        expression,
                        role,
                        rendered.sensitivity(),
                        CalcSql.dataType(rendered.type()),
                        before);
        return role == SemanticType.DIMENSION && next.dimension() == null
                ? withDimension(draft, next, dimensions)
                : draft.withField(next);
    }

    private static FieldSpec field(
            DatasetSpec draft,
            CaseRuleGroup rule,
            String expression,
            SemanticType role,
            int sensitivity,
            String dataType,
            @Nullable FieldSpec before) {
        return new FieldSpec(
                rule.targetAlias(),
                draft.base().alias(),
                "",
                dataType,
                role,
                before == null ? rule.targetAlias() : before.name(),
                "由生产 SQL 静态抽取（指纹 " + rule.nodeFingerprint() + "）",
                before == null ? sensitivity : Math.max(sensitivity, before.sensitivity()),
                before != null && before.hidden(),
                before == null || role != SemanticType.DIMENSION ? null : before.dimension(),
                false,
                Calc.expression(expression));
    }

    /** 与手工新建维度型计算字段一致，为它建立自己的语义维度。 */
    private static DatasetSpec withDimension(
            DatasetSpec draft, FieldSpec field, Set<String> existing) {
        String key = field.key();
        for (int n = 2; existing.contains(key) || draft.dimension(key).isPresent(); n++) {
            key = field.key() + "_" + n;
        }
        List<DimensionSpec> dimensions = new ArrayList<>(draft.dimensions());
        dimensions.add(
                new DimensionSpec(
                        key, field.name(), List.of(), DimensionType.NORMAL, null, List.of()));
        return draft.withDimensions(dimensions)
                .withField(
                        new FieldSpec(
                                field.key(),
                                field.alias(),
                                field.column(),
                                field.dataType(),
                                field.role(),
                                field.name(),
                                field.description(),
                                field.sensitivity(),
                                field.hidden(),
                                key,
                                field.suspectedSensitive(),
                                field.calc()));
    }

    /** 物理列对应的草稿字段。 */
    static String fieldOf(DatasetSpec draft, String table, String column) {
        List<String> aliases =
                draft.aliases().stream()
                        .filter(a ->
                                draft.tableOf(a).filter(t -> t.equalsIgnoreCase(table)).isPresent())
                        .toList();
        if (aliases.isEmpty()) {
            throw new UnsupportedRule("表 " + table + " 不在当前数据集中，请先关联");
        }
        if (aliases.size() > 1) {
            throw new UnsupportedRule("表 " + table + " 在数据集中关联了多次，无法确定列 " + column + " 对应的字段");
        }
        return draft.fields().stream()
                .filter(f -> !f.calculated() && f.alias().equals(aliases.getFirst()))
                .filter(f -> f.column().equalsIgnoreCase(column))
                .map(FieldSpec::key)
                .findFirst()
                .orElseThrow(() -> new UnsupportedRule("列 " + column + " 不在草稿的字段中，请先添加"));
    }
}

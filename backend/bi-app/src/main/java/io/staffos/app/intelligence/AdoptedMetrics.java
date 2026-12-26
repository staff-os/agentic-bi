package io.staffos.app.intelligence;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.jdbc.CaseExpressionWriter.UnsupportedRule;
import io.staffos.datasource.jdbc.ExtractedSqlRules.MetricFormulaCandidate;
import io.staffos.datasource.jdbc.MetricRuleReader;
import io.staffos.datasource.jdbc.MetricRuleReader.Aggregate;
import io.staffos.datasource.jdbc.MetricRuleReader.Condition;
import io.staffos.datasource.jdbc.MetricRuleReader.Formula;
import io.staffos.datasource.jdbc.MetricRuleReader.Pair;
import io.staffos.datasource.jdbc.MetricRuleReader.TableJoin;
import io.staffos.datasource.jdbc.QueryRuleExtractor.ExtractionResult;
import io.staffos.modeling.CalcExpression.CalcError;
import io.staffos.modeling.CalcSql;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.Calc;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.FilterSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.SpecCompiler;
import io.staffos.modeling.SpecValidator;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 把抽取到的指标公式和过滤条件加入草稿。
 *
 * <p>指标必须带上原 SQL 的全部过滤条件和关联，否则算出来的数会不同；不能等价表达时抛出 {@link UnsupportedRule}。
 */
final class AdoptedMetrics {
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{0,55}");
    private static final Pattern NUMBER =
            Pattern.compile(".*(?:INT|DEC|NUM|DOUBLE|FLOAT|REAL|MONEY|SERIAL).*");
    private static final Set<AggFunction> ON_MEASURES =
            Set.of(AggFunction.SUM, AggFunction.AVG, AggFunction.MIN, AggFunction.MAX);

    private final ExtractionResult source;
    private final DataSourceType type;
    private final Set<String> published;
    private final SemanticModel model;
    private final Predicate<String> replaces;
    private final Set<String> notes = new LinkedHashSet<>();

    /**
     * @param published 数据集已发布的指标标识；这些指标只能通过口径评审修改
     * @param model 提问人所在租户的语义模型，用于检查标识是否被占用
     * @param replaces 同名指标是否由之前采纳的规则产生；只有这种指标可以更新
     */
    AdoptedMetrics(
            ExtractionResult source,
            DataSourceType type,
            Set<String> published,
            SemanticModel model,
            Predicate<String> replaces) {
        this.source = source;
        this.type = type;
        this.published = published;
        this.model = model;
        this.replaces = replaces;
    }

    /** 需要管理员核对的事项。 */
    List<String> notes() {
        return List.copyOf(notes);
    }

    /** 加入一个指标及其全部条件。 */
    DatasetSpec metric(DatasetSpec draft, MetricFormulaCandidate rule) {
        String key = rule.targetAlias();
        if (!KEY.matcher(key).matches()) {
            throw new UnsupportedRule("别名需要以字母开头，只含字母、数字和下划线，最多 56 个字符");
        }
        MetricSpec before = draft.metric(key).orElse(null);
        checkKey(key, before);
        MetricRuleReader reader = reader(draft);
        Formula formula = reader.formula(key);
        MetricRuleReader.Conditions conditions = reader.conditions(draft.timeField());
        List<FilterSpec> filters =
                conditions.filters().stream().map(c -> filter(draft, c)).distinct().toList();

        DatasetSpec next = draft;
        Aggregate denominator = formula.denominator();
        next = operand(next, key + "_value", formula.value(), before != null);
        AggSpec value = spec(formula.value(), key + "_value");
        AggSpec below = null;
        if (denominator != null) {
            next = operand(next, key + "_base", denominator, before != null);
            below = spec(denominator, key + "_base");
            notes.add("比率「" + key + "」按小数计算。原 SQL 如果是两个整数相除，部分数据库会舍去小数，结果可能不同。");
        } else if (value.function() == AggFunction.SUM) {
            notes.add("求和指标默认可以跨日期累加。库存、余额这类数据请在指标页把可加性改为「期末值」。");
        }
        if (conditions.period()) {
            notes.add("原 SQL 中的日期范围没有写进指标，由查询时选择的日期决定。");
        }
        MetricSpec metric = metric(key, rule.nodeFingerprint(), value, below, filters, before);
        checkJoins(next, metric, reader.joins(next.base().table()));
        List<MetricSpec> metrics = new ArrayList<>(next.metrics());
        if (before == null) {
            metrics.add(metric);
        } else {
            metrics.replaceAll(m -> m.key().equals(key) ? metric : m);
        }
        return next.withMetrics(metrics);
    }

    /** 把一个条件加入草稿中尚未发布的指标，已有相同条件时不重复添加。 */
    DatasetSpec filter(DatasetSpec draft, String fingerprint, String metric) {
        MetricSpec before =
                draft.metric(metric).orElseThrow(() -> new UnsupportedRule("草稿中没有指标 " + metric));
        if (released(metric)) {
            throw new UnsupportedRule("指标 " + before.name() + " 已发布，请在指标目录中修改口径并提交评审");
        }
        FilterSpec added = filter(draft, reader(draft).condition(fingerprint));
        if (before.filters().contains(added)) {
            return draft;
        }
        List<FilterSpec> filters = new ArrayList<>(before.filters());
        filters.add(added);
        MetricSpec after =
                new MetricSpec(
                        before.key(),
                        before.name(),
                        before.synonyms(),
                        before.description(),
                        before.aggregation(),
                        before.numerator(),
                        before.denominator(),
                        filters,
                        before.additivity(),
                        before.unit(),
                        before.format(),
                        before.polarity(),
                        null);
        return draft.withMetrics(
                draft.metrics().stream().map(m -> m.key().equals(metric) ? after : m).toList());
    }

    private MetricRuleReader reader(DatasetSpec draft) {
        return new MetricRuleReader(
                source, (table, column) -> AdoptedRules.fieldOf(draft, table, column));
    }

    private boolean released(String key) {
        return published.contains(key);
    }

    private void checkKey(String key, @Nullable MetricSpec before) {
        if (released(key)) {
            throw new UnsupportedRule("同名指标已发布，请在指标目录中修改口径并提交评审");
        }
        if (before != null && !replaces.test(key)) {
            throw new UnsupportedRule("草稿中已有同名指标，请在 SQL 中换一个别名");
        }
        if (SpecValidator.metricTaken(model, key)) {
            throw new UnsupportedRule("指标标识已被占用，请在 SQL 中换一个别名");
        }
    }

    private static MetricSpec metric(
            String key,
            String fingerprint,
            AggSpec value,
            @Nullable AggSpec below,
            List<FilterSpec> filters,
            @Nullable MetricSpec before) {
        boolean ratio = below != null;
        boolean sums = value.function() == AggFunction.SUM || value.function() == AggFunction.COUNT;
        Additivity additivity = !ratio && sums ? Additivity.ADDITIVE : Additivity.NON_ADDITIVE;
        if (before != null
                && additivity == Additivity.ADDITIVE
                && before.additivity() == Additivity.SEMI_ADDITIVE) {
            additivity = Additivity.SEMI_ADDITIVE;
        }
        return new MetricSpec(
                key,
                before == null ? key : before.name(),
                before == null ? List.of() : before.synonyms(),
                before == null ? "由生产 SQL 静态抽取（指纹 " + fingerprint + "）" : before.description(),
                ratio ? null : value,
                ratio ? value : null,
                below,
                filters,
                additivity,
                before == null ? "" : before.unit(),
                before == null ? "number" : before.format(),
                before == null ? Polarity.HIGHER_BETTER : before.polarity(),
                null);
    }

    private static AggSpec spec(Aggregate a, String calculated) {
        return new AggSpec(a.function(), Objects.requireNonNullElse(a.field(), calculated));
    }

    /** 聚合表达式先建成隐藏的计算字段；直接聚合列时只核对角色。 */
    private DatasetSpec operand(DatasetSpec draft, String key, Aggregate a, boolean update) {
        String field = a.field();
        if (field != null) {
            FieldSpec f = draft.field(field).orElseThrow();
            if (ON_MEASURES.contains(a.function()) && f.role() != SemanticType.MEASURE) {
                throw new UnsupportedRule("字段 " + f.name() + " 不是度量，不能求和、平均或取最值，请先在字段页核对角色");
            }
            return draft;
        }
        FieldSpec before = draft.field(key).orElse(null);
        if (before != null && !(update && before.calculated())) {
            throw new UnsupportedRule("草稿中已有字段 " + key + "，请在 SQL 中换一个别名");
        }
        String expression = Objects.requireNonNullElseGet(a.expression(), () -> everyRow(draft));
        FieldSpec trial = calculated(draft, key, expression, "", 0);
        try {
            CalcSql.Rendered r =
                    CalcSql.render(draft.withField(trial), trial, SpecCompiler.dialect(type));
            return draft.withField(
                    calculated(
                            draft,
                            key,
                            expression,
                            CalcSql.dataType(r.type()),
                            before == null
                                    ? r.sensitivity()
                                    : Math.max(r.sensitivity(), before.sensitivity())));
        } catch (CalcError e) {
            throw new UnsupportedRule(e.describe());
        }
    }

    /** 每一行都得到 1，用来统计行数。计算字段必须引用字段，这里引用主表中级别最低的一个。 */
    private static String everyRow(DatasetSpec draft) {
        String key =
                draft.fields().stream()
                        .filter(f -> !f.calculated() && f.alias().equals(draft.base().alias()))
                        .min(java.util.Comparator.comparingInt(FieldSpec::sensitivity))
                        .map(FieldSpec::key)
                        .orElseThrow(() -> new UnsupportedRule("草稿中没有主表字段，无法统计行数"));
        return "CASE WHEN [" + key + "] IS NULL THEN 1 ELSE 1 END";
    }

    private static FieldSpec calculated(
            DatasetSpec draft, String key, String expression, String dataType, int sensitivity) {
        return new FieldSpec(
                key,
                draft.base().alias(),
                "",
                dataType,
                SemanticType.MEASURE,
                key,
                "由生产 SQL 静态抽取，供指标计算使用",
                sensitivity,
                true,
                null,
                false,
                Calc.expression(expression));
    }

    private static FilterSpec filter(DatasetSpec draft, Condition c) {
        FieldSpec f = draft.field(c.field()).orElseThrow();
        if (!"is_null".equals(c.op())) {
            String type = f.dataType().toUpperCase(Locale.ROOT);
            if (f.role() == SemanticType.TIME || type.contains("DATE") || type.contains("TIME")) {
                throw new UnsupportedRule(
                        "日期条件用的是 " + f.key() + "，不是主时间字段上的连续范围。指标的日期由查询决定，请先核对主时间字段或去掉这个条件");
            }
            if (NUMBER.matcher(type).matches() != c.number()) {
                throw new UnsupportedRule("字段 " + f.key() + " 是 " + f.dataType() + "，与条件中的取值类型不同");
            }
        }
        return new FilterSpec(c.field(), c.op(), c.values());
    }

    /** 原 SQL 的关联都要在草稿中。平台只在用到某张表的字段时才关联它，因此没有用到的内连接不能等价表达。 */
    private void checkJoins(DatasetSpec draft, MetricSpec metric, List<TableJoin> joins) {
        Set<String> used = usedAliases(draft, metric);
        for (TableJoin j : joins) {
            JoinSpec known =
                    draft.joins().stream()
                            .filter(x -> x.table().equalsIgnoreCase(j.lookup()))
                            .findFirst()
                            .orElseThrow(() ->
                                    new UnsupportedRule("SQL 关联了 " + j.lookup() + "，请同时采纳这条关联"));
            if (!same(known, j)) {
                throw new UnsupportedRule("草稿中 " + j.lookup() + " 的关联方式或关联列与 SQL 不同");
            }
            if (j.inner() && !used.contains(known.alias())) {
                throw new UnsupportedRule(
                        "SQL 用内连接 "
                                + j.lookup()
                                + " 排除了未匹配的行，但指标没有用到这张表的字段，平台取数时不会关联它，结果可能不同。不需要排除时请改为 LEFT JOIN");
            }
        }
    }

    private Set<String> usedAliases(DatasetSpec draft, MetricSpec m) {
        Set<String> keys = new LinkedHashSet<>();
        for (AggSpec a : java.util.Arrays.asList(m.aggregation(), m.numerator(), m.denominator())) {
            if (a != null) {
                keys.add(a.field());
            }
        }
        m.filters().forEach(f -> keys.add(f.field()));
        Set<String> out = new HashSet<>();
        for (String key : keys) {
            FieldSpec f = draft.field(key).orElseThrow();
            if (f.calculated()) {
                out.addAll(CalcSql.render(draft, f, SpecCompiler.dialect(type)).uses());
            } else {
                out.add(f.alias());
            }
        }
        return out;
    }

    /** 关联类型和关联列是否一致，不计顺序和大小写。 */
    static boolean same(JoinSpec known, TableJoin j) {
        Set<String> mine = new HashSet<>();
        for (KeyPair k : known.keys()) {
            mine.add(pair(k.baseColumn(), k.lookupColumn()));
        }
        Set<String> theirs = new HashSet<>();
        for (Pair k : j.keys()) {
            theirs.add(pair(k.baseColumn(), k.lookupColumn()));
        }
        return mine.equals(theirs) && (known.type() == JoinType.INNER) == j.inner();
    }

    private static String pair(String base, String lookup) {
        return (base + "=" + lookup).toLowerCase(Locale.ROOT);
    }
}

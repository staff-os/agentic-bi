package io.staffos.metrics;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Checks a proposed definition against its dataset, with messages a data steward can act on. */
final class DefinitionCheck {
    static final int MAX_REASON = 500;
    static final int MAX_VALUES = 100;
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{1,62}");

    private static final Set<String> OPS =
            Set.of(
                    "eq", "ne", "in", "not_in", "gt", "gte", "lt", "lte", "between", "like",
                    "is_null");

    private DefinitionCheck() {}

    static void identity(
            SemanticModel m, MetricChangeStore store, String key, String name, String tenant) {
        if (!KEY.matcher(key).matches()) {
            throw invalid("标识只能用小写字母开头，包含小写字母、数字和下划线，2–63 个字符");
        }
        if (m.unfiltered().metric(key).isPresent() || store.composite(key).isPresent()) {
            throw invalid("已有标识为 " + key + " 的指标");
        }
        if (name.isEmpty() || name.length() > 50) {
            throw invalid("请填写 1–50 个字的名称");
        }
        Set<String> taken = new LinkedHashSet<>();
        m.metrics()
                .forEach(x -> {
                    taken.add(x.name());
                    taken.addAll(x.synonyms());
                });
        store.composites().stream()
                .filter(x -> x.tenant() == null || tenant.equals(x.tenant()))
                .forEach(x -> taken.add(x.name()));
        if (taken.contains(name)) {
            throw invalid("名称「" + name + "」已被其他指标使用");
        }
    }

    static String reason(@Nullable String reason) {
        String r = reason == null ? "" : reason.strip();
        if (r.isEmpty()) {
            throw invalid("请填写修改原因");
        }
        if (r.length() > MAX_REASON) {
            throw invalid("修改原因最多 " + MAX_REASON + " 字");
        }
        return r;
    }

    /** Checks an atomic metric's definition on {@code ds}. */
    static void atomic(Definition d, Dataset ds) {
        if (d.expression() != null) {
            throw invalid("原子指标不能改成表达式；请新建复合指标");
        }
        Aggregation agg = d.aggregation();
        Aggregation num = d.numerator();
        Aggregation den = d.denominator();
        boolean ratio = num != null || den != null;
        if (agg == null && !ratio) {
            throw invalid("请选择计算方式");
        }
        if (agg != null && ratio) {
            throw invalid("计算方式只能是一种：聚合或比率");
        }
        if (ratio && (num == null || den == null)) {
            throw invalid("比率需要同时设置分子和分母");
        }
        for (Aggregation a : new Aggregation[] {agg, num, den}) {
            if (a != null) {
                aggregation(a, ds);
            }
        }
        Additivity widest = ratio ? Additivity.NON_ADDITIVE : widest(agg);
        if (d.additivity().ordinal() < widest.ordinal()) {
            throw invalid(
                    "「" + label(d.additivity()) + "」比计算方式允许的更宽，最多只能设为「" + label(widest) + "」");
        }
        d.filters().forEach(f -> filter(f, ds));
        var time = ds.field(d.timeField());
        if (time.isEmpty() || time.get().semanticType() != SemanticType.TIME) {
            throw invalid("时间字段 " + d.timeField() + " 不是数据集「" + ds.name() + "」上的时间字段");
        }
    }

    private static void filter(FieldFilter f, Dataset ds) {
        if (ds.field(f.field()).isEmpty()) {
            throw invalid("过滤字段 " + f.field() + " 不在数据集「" + ds.name() + "」上");
        }
        if (!OPS.contains(f.op())) {
            throw invalid("不支持的过滤条件 " + f.op());
        }
        if (f.values().size() > MAX_VALUES) {
            throw invalid("过滤取值最多 " + MAX_VALUES + " 个");
        }
        if (!"is_null".equals(f.op()) && f.values().isEmpty()) {
            throw invalid("过滤条件「" + f.field() + "」缺少取值");
        }
    }

    private static void aggregation(Aggregation a, Dataset ds) {
        var f =
                ds.field(a.field())
                        .orElseThrow(
                                () -> invalid("字段 " + a.field() + " 不在数据集「" + ds.name() + "」上"));
        boolean counting = a.fn() == AggFunction.COUNT || a.fn() == AggFunction.COUNT_DISTINCT;
        boolean numeric =
                f.semanticType() == SemanticType.MEASURE
                        || f.semanticType() == SemanticType.IDENTIFIER;
        if (!counting && f.semanticType() != SemanticType.MEASURE) {
            throw invalid("只能对度量字段求和、平均或取最值；" + f.key() + " 不是度量");
        }
        if (counting && !numeric) {
            throw invalid("只能对度量或标识字段计数；" + f.key() + " 不是");
        }
    }

    /** The widest roll-up an aggregation allows. */
    static Additivity widest(@Nullable Aggregation a) {
        if (a == null) {
            return Additivity.NON_ADDITIVE;
        }
        return switch (a.fn()) {
            case SUM, COUNT -> Additivity.ADDITIVE;
            case MIN, MAX -> Additivity.SEMI_ADDITIVE;
            case COUNT_DISTINCT, AVG -> Additivity.NON_ADDITIVE;
        };
    }

    private static String label(Additivity a) {
        return switch (a) {
            case ADDITIVE -> "可加";
            case SEMI_ADDITIVE -> "半可加";
            case NON_ADDITIVE -> "不可加";
        };
    }

    static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    /** Checks a new definition of a metric against the kind of metric it is. */
    static void change(SemanticModel m, Metric metric, String dataset, Definition d) {
        if (metric.type() == MetricType.COMPOSITE) {
            if (!d.composite()) {
                throw invalid("复合指标只能修改表达式");
            }
            List<String> inputs;
            try {
                inputs = MetricExpression.metrics(String.valueOf(d.expression()));
            } catch (IllegalArgumentException e) {
                throw invalid(String.valueOf(e.getMessage()));
            }
            for (String in : inputs) {
                var dep = m.metric(in).filter(x -> x.type() == MetricType.ATOMIC);
                if (dep.isEmpty()) {
                    throw invalid("表达式里的 " + in + " 不是原子指标");
                }
                String defCal = dep.get().defaultCaliber();
                if (defCal != null && m.caliber(defCal).map(c -> c.isConversion()).orElse(false)) {
                    throw invalid("复合指标暂不支持引用转化指标 " + in);
                }
            }
            return;
        }
        var conv = d.conversion();
        if (conv != null) {
            conversion(m, metric, d, conv);
            return;
        }
        Dataset ds = m.dataset(dataset).orElseThrow(() -> invalid("指标的来源数据集 " + dataset + " 不存在"));
        atomic(d, ds);
    }

    private static void conversion(
            SemanticModel m,
            Metric metric,
            Definition d,
            io.staffos.semantic.model.ConversionSpec conv) {
        if (d.expression() != null
                || d.aggregation() != null
                || d.numerator() != null
                || d.denominator() != null) {
            throw invalid("转化指标不能同时设置表达式、聚合或比率");
        }
        if (!d.filters().isEmpty()) {
            throw invalid("转化指标暂不支持在转化口径上附加过滤条件，请在基准或目标原子指标上配置");
        }
        if (metric.key().equals(conv.baseMetric())
                || metric.key().equals(conv.conversionMetric())) {
            throw invalid("转化指标不能引用自身作为基准或目标指标");
        }
        if (m.metric(conv.baseMetric()).isEmpty()) {
            throw invalid("转化基准指标 " + conv.baseMetric() + " 不存在");
        }
        if (m.metric(conv.conversionMetric()).isEmpty()) {
            throw invalid("转化目标指标 " + conv.conversionMetric() + " 不存在");
        }
    }
}

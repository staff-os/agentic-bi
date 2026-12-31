package io.staffos.agent.tool;

import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberResolver;
import io.staffos.semantic.service.CaliberText;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * 一个指标按口径拆成的几项。复合指标拆成表达式里的指标，比率拆成分子和分母。
 *
 * <p>分子和分母不是已发布的指标，只在 {@code model} 这份临时副本里登记，沿用原口径的数据集、过滤和时间字段。取数仍由查询编译器检查字段密级和行权限。
 *
 * @param caliber 拆解所依据的口径
 * @param expression 由各项算出指标的表达式
 * @param items 各项，顺序与表达式一致
 * @param model 能查询各项的模型
 */
public record MetricParts(
        MetricCaliber caliber, String expression, List<Item> items, SemanticModel model) {
    private static final String NUMERATOR = "part_numerator";
    private static final String DENOMINATOR = "part_denominator";
    private static final CaliberResolver CALIBERS = new CaliberResolver();

    /** 其中一项。 */
    public record Item(String key, String name) {}

    /** 按当前用户使用的口径拆解。单一聚合的指标没有构成，返回空。 */
    public static Optional<MetricParts> of(SemanticModel model, String metricKey, Scope scope) {
        Metric metric = model.metric(metricKey).orElse(null);
        if (metric == null) {
            return Optional.empty();
        }
        MetricCaliber c = CALIBERS.resolve(model, metricKey, null, scope.userId()).caliber();
        String expression = c.expression();
        if (expression != null) {
            List<Item> items =
                    MetricExpression.metrics(expression).stream()
                            .map(k -> new Item(k, model.metric(k).map(Metric::name).orElse(k)))
                            .toList();
            return items.size() < 2
                    ? Optional.empty()
                    : Optional.of(new MetricParts(c, expression, items, model));
        }
        if (!c.isRatio()) {
            return Optional.empty();
        }
        var ds = model.dataset(c.dataset()).orElse(null);
        Aggregation top = Objects.requireNonNull(c.numerator());
        Aggregation bottom = Objects.requireNonNull(c.denominator());
        String over = CaliberText.part(top, ds);
        String under = CaliberText.part(bottom, ds);
        if (over.equals(under)) {
            over += "（分子）";
            under += "（分母）";
        }
        SemanticModel.Builder b = model.toBuilder().version(model.version());
        register(b, metric, c, NUMERATOR, over, top);
        register(b, metric, c, DENOMINATOR, under, bottom);
        return Optional.of(
                new MetricParts(
                        c,
                        NUMERATOR + " / " + DENOMINATOR,
                        List.of(new Item(NUMERATOR, over), new Item(DENOMINATOR, under)),
                        b.build()));
    }

    private static void register(
            SemanticModel.Builder b,
            Metric metric,
            MetricCaliber c,
            String key,
            String name,
            Aggregation aggregation) {
        String id = key + "@v1";
        b.putMetric(
                new Metric(
                        key,
                        name,
                        List.of(),
                        name,
                        metric.domain(),
                        MetricType.ATOMIC,
                        "",
                        "number",
                        metric.polarity(),
                        id,
                        metric.owner(),
                        List.of(),
                        null));
        b.putCaliber(
                new MetricCaliber(
                        id,
                        key,
                        1,
                        c.dataset(),
                        aggregation,
                        null,
                        null,
                        c.filters(),
                        c.timeField(),
                        c.additivity(),
                        c.scenario(),
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        c.approver(),
                        null,
                        null,
                        c.nonAdditive(),
                        // 比率与转化定义互斥，分子和分母是普通聚合
                        null));
    }

    /** 一次查出各项的本期值和对比期值。 */
    public SemanticQuery query(
            TimeSpec.TimeRange range, String compare, @Nullable FilterNode filters) {
        return new SemanticQuery(
                SemanticQuery.VERSION,
                null,
                items.stream().map(i -> MetricRef.of(i.key())).toList(),
                List.of(),
                List.of(),
                filters,
                null,
                new TimeSpec(null, null, range, List.of(compare), null, null),
                List.of(),
                null,
                null);
    }
}

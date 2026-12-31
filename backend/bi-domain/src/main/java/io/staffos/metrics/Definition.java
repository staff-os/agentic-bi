package io.staffos.metrics;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.ConversionSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.NonAdditiveSpec;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * How a caliber computes: what a draft edits. Exactly one of {@code aggregation}, {@code
 * numerator}+{@code denominator}, {@code expression}, or {@code conversion} is set.
 *
 * @param aggregation the aggregate of a plain metric
 * @param numerator numerator of a ratio
 * @param denominator denominator of a ratio
 * @param filters predicates that are part of the definition
 * @param timeField dataset field the time range applies to; empty for a composite
 * @param additivity roll-up rule
 * @param expression arithmetic over atomic metric keys, for a composite metric
 * @param effectiveFrom 口径生效日期，即从哪个业务日期起适用新口径，只用于提示口径变化。留空时取批准生效当天；与平台何时切换当前口径（计划生效时间）无关
 * @param nonAdditive 半累加窗口定义（可选）
 * @param conversion 漏斗转化定义（可选）
 */
public record Definition(
        @Nullable Aggregation aggregation,
        @Nullable Aggregation numerator,
        @Nullable Aggregation denominator,
        List<FieldFilter> filters,
        String timeField,
        Additivity additivity,
        @Nullable String expression,
        @Nullable LocalDate effectiveFrom,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable NonAdditiveSpec nonAdditive,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable ConversionSpec conversion) {

    /** 没有指定生效日期和扩展窗口的定义。 */
    public Definition(
            @Nullable Aggregation aggregation,
            @Nullable Aggregation numerator,
            @Nullable Aggregation denominator,
            List<FieldFilter> filters,
            String timeField,
            Additivity additivity,
            @Nullable String expression) {
        this(
                aggregation,
                numerator,
                denominator,
                filters,
                timeField,
                additivity,
                expression,
                null,
                null,
                null);
    }

    /** 没有指定扩展窗口的定义。 */
    public Definition(
            @Nullable Aggregation aggregation,
            @Nullable Aggregation numerator,
            @Nullable Aggregation denominator,
            List<FieldFilter> filters,
            String timeField,
            Additivity additivity,
            @Nullable String expression,
            @Nullable LocalDate effectiveFrom) {
        this(
                aggregation,
                numerator,
                denominator,
                filters,
                timeField,
                additivity,
                expression,
                effectiveFrom,
                null,
                null);
    }

    public Definition {
        filters = filters == null ? List.of() : List.copyOf(filters);
        timeField = timeField == null ? "" : timeField;
        additivity = additivity == null ? Additivity.NON_ADDITIVE : additivity;
    }

    /** The definition of an existing caliber. */
    public static Definition of(MetricCaliber c) {
        return new Definition(
                c.aggregation(),
                c.numerator(),
                c.denominator(),
                c.filters(),
                c.timeField(),
                c.additivity(),
                c.expression(),
                c.effectiveFrom(),
                c.nonAdditive(),
                c.conversion());
    }

    /** 同一计算方式，换一个生效日期。 */
    Definition from(@Nullable LocalDate date) {
        return new Definition(
                aggregation,
                numerator,
                denominator,
                filters,
                timeField,
                additivity,
                expression,
                date,
                nonAdditive,
                conversion);
    }

    /** 同一计算方式，换过滤条件。生效日期由新版本重新确定。 */
    public Definition withFilters(List<FieldFilter> next) {
        return new Definition(
                aggregation,
                numerator,
                denominator,
                next,
                timeField,
                additivity,
                expression,
                null,
                nonAdditive,
                conversion);
    }

    /** A composite metric's definition. */
    public static Definition composite(String expression) {
        return new Definition(
                null, null, null, List.of(), "", Additivity.NON_ADDITIVE, expression.strip());
    }

    /** True for a composite metric. */
    public boolean composite() {
        return expression != null;
    }

    /** This definition as a caliber of {@code metric} on {@code dataset}. */
    public MetricCaliber toCaliber(
            String metric,
            int version,
            String dataset,
            String scenario,
            CaliberStatus status,
            @Nullable String approver) {
        return new MetricCaliber(
                metric + "@v" + version,
                metric,
                version,
                expression == null ? dataset : "",
                aggregation,
                numerator,
                denominator,
                filters,
                expression == null ? timeField : "",
                expression == null ? additivity : Additivity.NON_ADDITIVE,
                scenario,
                effectiveFrom,
                null,
                status,
                approver,
                expression,
                null,
                nonAdditive,
                conversion);
    }
}

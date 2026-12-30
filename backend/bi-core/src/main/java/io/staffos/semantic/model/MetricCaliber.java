package io.staffos.semantic.model;

import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One version of how a metric is computed. Published versions are read-only; a change creates a new
 * version. Exactly one of {@code aggregation}, {@code numerator}+{@code denominator} or {@code
 * expression} is set. A composite caliber ({@code expression}) computes from other metrics' current
 * calibers and has no dataset or time field of its own.
 *
 * @param id {@code metric@vN}
 * @param metric metric key
 * @param version version number
 * @param dataset dataset key the caliber is computed on
 * @param aggregation the aggregate for additive and semi-additive calibers
 * @param numerator numerator of a ratio caliber
 * @param denominator denominator of a ratio caliber
 * @param filters predicates that are part of the definition (e.g. exclude test accounts)
 * @param timeField dataset field key used for time ranges
 * @param additivity roll-up rule
 * @param scenario where this caliber applies
 * @param effectiveFrom 口径适用的首个业务日期。只用于提示口径变化，不影响取数
 * @param effectiveTo 部署目录声明的最后一天。平台内的版本由后一版的生效日期推算，保持为空
 * @param status lifecycle state
 * @param approver who approved the version
 * @param expression for a composite metric: arithmetic over atomic metric keys, e.g. {@code gmv /
 *     order_cnt}
 * @param replaces 批准时被替换的口径版本，回滚后据此跳过不再使用的版本；部署目录和升级前的版本为空
 */
public record MetricCaliber(
        String id,
        String metric,
        int version,
        String dataset,
        @Nullable Aggregation aggregation,
        @Nullable Aggregation numerator,
        @Nullable Aggregation denominator,
        List<FieldFilter> filters,
        String timeField,
        Additivity additivity,
        String scenario,
        @Nullable LocalDate effectiveFrom,
        @Nullable LocalDate effectiveTo,
        CaliberStatus status,
        @Nullable String approver,
        @Nullable String expression,
        @Nullable String replaces,
        @com.fasterxml.jackson.annotation.JsonInclude(
                        com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                @Nullable NonAdditiveSpec nonAdditive,
        @com.fasterxml.jackson.annotation.JsonInclude(
                        com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                @Nullable ConversionSpec conversion) {

    @SuppressWarnings("checkstyle:ParameterNumber")
    public MetricCaliber(
            String id,
            String metric,
            int version,
            String dataset,
            @Nullable Aggregation aggregation,
            @Nullable Aggregation numerator,
            @Nullable Aggregation denominator,
            List<FieldFilter> filters,
            String timeField,
            Additivity additivity,
            String scenario,
            @Nullable LocalDate effectiveFrom,
            @Nullable LocalDate effectiveTo,
            CaliberStatus status,
            @Nullable String approver,
            @Nullable String expression,
            @Nullable String replaces) {
        this(
                id,
                metric,
                version,
                dataset,
                aggregation,
                numerator,
                denominator,
                filters,
                timeField,
                additivity,
                scenario,
                effectiveFrom,
                effectiveTo,
                status,
                approver,
                expression,
                replaces,
                null,
                null);
    }

    public MetricCaliber {
        filters = io.staffos.common.Copies.list(filters);
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isConversion() {
        return conversion != null;
    }

    /** True for a composite metric's caliber. */
    public boolean isComposite() {
        return expression != null;
    }

    public boolean isRatio() {
        return numerator != null && denominator != null;
    }

    /** The same version with another status (and approver when one is given). */
    public MetricCaliber withStatus(CaliberStatus next, @Nullable String by) {
        return new MetricCaliber(
                id,
                metric,
                version,
                dataset,
                aggregation,
                numerator,
                denominator,
                filters,
                timeField,
                additivity,
                scenario,
                effectiveFrom,
                effectiveTo,
                next,
                by == null ? approver : by,
                expression,
                replaces,
                nonAdditive,
                conversion);
    }

    /** 同一版本，补上批准时确定的生效日期和被替换的版本。 */
    public MetricCaliber effective(@Nullable LocalDate from, @Nullable String replaced) {
        return new MetricCaliber(
                id,
                metric,
                version,
                dataset,
                aggregation,
                numerator,
                denominator,
                filters,
                timeField,
                additivity,
                scenario,
                from,
                effectiveTo,
                status,
                approver,
                expression,
                replaced,
                nonAdditive,
                conversion);
    }

    /** A new draft version derived from this one with different filters. */
    public MetricCaliber nextDraft(int nextVersion, List<FieldFilter> nextFilters, String why) {
        return new MetricCaliber(
                metric + "@v" + nextVersion,
                metric,
                nextVersion,
                dataset,
                aggregation,
                numerator,
                denominator,
                nextFilters,
                timeField,
                additivity,
                why,
                null,
                null,
                CaliberStatus.DRAFT,
                null,
                expression,
                null);
    }

    /**
     * This version renumbered as another version of the same metric, with a new status. Used when a
     * stored change is applied to the semantic layer.
     */
    public MetricCaliber asVersion(int nextVersion, CaliberStatus nextStatus, String why) {
        return new MetricCaliber(
                metric + "@v" + nextVersion,
                metric,
                nextVersion,
                dataset,
                aggregation,
                numerator,
                denominator,
                filters,
                timeField,
                additivity,
                why,
                effectiveFrom,
                effectiveTo,
                nextStatus,
                approver,
                expression,
                replaces);
    }

    /**
     * Content identity used by the conflict arbiter: everything except status, approver and effective
     * dates.
     */
    public String contentSignature() {
        return dataset
                + "|"
                + aggregation
                + "|"
                + numerator
                + "|"
                + denominator
                + "|"
                + filters
                + "|"
                + timeField
                + "|"
                + additivity
                + "|"
                + expression;
    }
}

package io.staffos.query.compile;

import io.staffos.common.mask.MaskPattern;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.time.ResolvedTime;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Output of the compiler: SQL with parameters plus everything needed for lineage and caching.
 *
 * @param query the normalized query that was compiled
 * @param dataSource data source key to run on
 * @param dialect target dialect
 * @param sql SQL text with {@code ?} placeholders
 * @param params bind parameters in order
 * @param columns result columns in order; {@code bi_is_total} is internal and not listed
 * @param calibers caliber ids used
 * @param datasets dataset keys used
 * @param resolvedTime absolute time range, or null when the query has no time spec
 * @param limit applied row limit (detail rows)
 * @param hasTotalRow whether the last row is a total
 * @param warnings notes for the user
 * @param fingerprint hash of the normalized query with resolved dates and calibers
 * @param sqlHash hash of SQL and parameters
 * @param aclFingerprint hash of the permissions in force
 * @param modelVersion semantic model version
 * @param masks result columns shown masked to this user, with how they are masked
 * @param labels words to show for stored codes, by result column
 * @param metricTraces structured caliber traces for queried metrics and composite components
 * @param fieldTraces structured field-level lineage across measures, filters, time, dims and ACLs
 * @param rowFilters human-readable row-level security predicates injected into the query
 * @param maskedFields display names of columns masked for the caller
 */
public record CompiledQuery(
        SemanticQuery query,
        String dataSource,
        Dialect dialect,
        String sql,
        List<Object> params,
        List<OutputColumn> columns,
        List<String> calibers,
        List<String> datasets,
        @Nullable ResolvedTime resolvedTime,
        int limit,
        boolean hasTotalRow,
        List<String> warnings,
        String fingerprint,
        String sqlHash,
        String aclFingerprint,
        long modelVersion,
        Map<String, MaskPattern> masks,
        Map<String, Map<String, String>> labels,
        List<Lineage.MetricTrace> metricTraces,
        List<Lineage.FieldTrace> fieldTraces,
        List<String> rowFilters,
        List<String> maskedFields,
        List<QualityLookup.Target> qualityTargets,
        @Nullable ResolvedTime snapshotCutoff) {

    /** 仅最新快照的内部返回列，由执行层取出后从结果移除。 */
    public static final String SNAPSHOT_DAY = "bi_snapshot_day";

    /** 快照在执行后才有确切日期。无可见快照时不声称已覆盖今天。 */
    public List<QualityLookup.Target> targetsFor(@Nullable ResolvedTime actual) {
        if (snapshotCutoff == null) {
            return qualityTargets;
        }
        List<ResolvedTime.Period> periods = actual == null ? List.of() : List.of(actual.period());
        return qualityTargets.stream()
                .map(t ->
                        new QualityLookup.Target(
                                t.dataset(),
                                t.source(),
                                t.binding(),
                                t.primaryTime(),
                                t.zone(),
                                periods))
                .toList();
    }

    public ResolvedTime snapshotTime(Object stamp, @Nullable ResolvedTime previous) {
        var cutoff = java.util.Objects.requireNonNull(snapshotCutoff);
        var date = java.time.LocalDate.parse(stamp.toString());
        if (date.isAfter(cutoff.end()) || previous != null && !previous.end().equals(date)) {
            throw new io.staffos.common.BiException(
                    io.staffos.common.ErrorCode.INVALID_QUERY, "未能确认统一的快照日期");
        }
        return new ResolvedTime(date, date, Map.of(), cutoff.timezone(), cutoff.calendar(), null);
    }

    public SemanticQuery effective(@Nullable ResolvedTime actual) {
        if (snapshotCutoff == null || actual == null) {
            return query;
        }
        var t = query.time();
        var range = TimeSpec.TimeRange.absolute(actual.start(), actual.end());
        return query.withTime(
                new TimeSpec(
                        t == null ? null : t.field(),
                        null,
                        range,
                        List.of(),
                        t == null ? null : t.timezone(),
                        t == null ? null : t.calendar()));
    }

    public CompiledQuery {
        params = List.copyOf(params);
        qualityTargets = List.copyOf(qualityTargets);
        columns = List.copyOf(columns);
        calibers = List.copyOf(calibers);
        datasets = List.copyOf(datasets);
        warnings = List.copyOf(warnings);
        masks = Map.copyOf(masks);
        labels = Map.copyOf(labels);
        metricTraces = metricTraces == null ? List.of() : List.copyOf(metricTraces);
        fieldTraces = fieldTraces == null ? List.of() : List.copyOf(fieldTraces);
        rowFilters = rowFilters == null ? List.of() : List.copyOf(rowFilters);
        maskedFields = maskedFields == null ? List.of() : List.copyOf(maskedFields);
    }
}

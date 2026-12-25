package io.staffos.monitor;

import io.staffos.analysis.SeriesAnalytics;
import io.staffos.analysis.SeriesAnalytics.Latest;
import io.staffos.common.Scope;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Reads a metric's own history for one person and judges the checked period against it. */
final class AlertHistory {
    /** Rows {@link QueryService#analysisPage} returns at most. */
    private static final int PAGE = 1000;

    static final String NO_VALUE = "本期没有数据";

    private final QueryService queries;

    AlertHistory(QueryService queries) {
        this.queries = queries;
    }

    /**
     * The checked period against its history.
     *
     * @param latest the comparison, or null when it cannot be made
     * @param reason why it cannot be made, or null
     */
    record Judgement(@Nullable Latest latest, @Nullable String reason) {}

    /**
     * The metric per period, up to and including the checked one.
     *
     * @param members values of the split dimension to read; empty means all
     */
    SemanticQuery query(AlertSpec a, List<Object> members) {
        List<FilterNode> filters = new ArrayList<>();
        a.where().forEach((dim, values) -> filters.add(FilterNode.leaf(dim, "in", values)));
        String split = a.splitBy();
        if (split != null && !members.isEmpty()) {
            filters.add(FilterNode.leaf(split, "in", List.copyOf(members)));
        }
        Grain.History h = a.grain().history();
        return new SemanticQuery(
                SemanticQuery.VERSION,
                null,
                List.of(MetricRef.of(a.metric())),
                List.of(),
                split == null ? List.of() : List.of(DimensionRef.of(split)),
                filters.isEmpty() ? null : FilterNode.and(filters),
                null,
                new TimeSpec(
                        null,
                        a.grain().name().toLowerCase(java.util.Locale.ROOT),
                        TimeRange.relative(h.relative(), h.size()),
                        List.of(),
                        null,
                        null),
                List.of(new OrderBy("period", true)),
                PAGE,
                new SemanticQuery.Options("none", null, "prefer", null));
    }

    /**
     * Judges the period starting on {@code start}.
     *
     * @param members values of the split dimension, or one null without a split
     * @return a judgement for every member
     */
    Map<@Nullable Object, Judgement> judge(
            AlertSpec a, Scope scope, LocalDate start, List<@Nullable Object> members) {
        Map<@Nullable Object, Map<LocalDate, Double>> series = new HashMap<>();
        String split = a.splitBy();
        if (split == null) {
            read(a, scope, List.of(), series);
        } else {
            List<Object> known = new ArrayList<>();
            for (Object m : members) {
                if (m != null) {
                    known.add(m);
                }
            }
            // A page holds every period of this many members.
            int batch = PAGE / a.grain().history().size();
            for (int i = 0; i < known.size(); i += batch) {
                read(a, scope, known.subList(i, Math.min(known.size(), i + batch)), series);
            }
        }
        Map<@Nullable Object, Judgement> out = new HashMap<>();
        for (Object m : members) {
            out.put(m, judge(a.grain(), start, series.getOrDefault(m, Map.of())));
        }
        return out;
    }

    private void read(
            AlertSpec a,
            Scope scope,
            List<Object> members,
            Map<@Nullable Object, Map<LocalDate, Double>> series) {
        for (Map<String, Object> row : queries.analysisPage(query(a, members), scope).rows()) {
            Object period = row.get("period");
            Double value = Values.toDouble(row.get(a.metric()));
            if (period == null || value == null) {
                continue;
            }
            series.computeIfAbsent(
                            a.splitBy() == null ? null : row.get(a.splitBy()), k -> new HashMap<>())
                    .put(LocalDate.parse(String.valueOf(period).substring(0, 10)), value);
        }
    }

    /** Uses the unbroken run of periods that ends with the checked one; gaps are never filled in. */
    static Judgement judge(Grain grain, LocalDate start, Map<LocalDate, Double> values) {
        List<Double> run = new ArrayList<>();
        LocalDate at = start;
        for (Double v = values.get(at);
                v != null && Double.isFinite(v) && Math.abs(v) <= 1e30;
                v = values.get(at)) {
            run.add(v);
            at = grain.previous(at);
        }
        if (run.isEmpty()) {
            return new Judgement(null, NO_VALUE);
        }
        Grain.History h = grain.history();
        if (run.size() < h.least()) {
            return new Judgement(
                    null,
                    "历史数据不足，需要连续 "
                            + h.least()
                            + " "
                            + h.unit()
                            + "的数据，当前 "
                            + run.size()
                            + " "
                            + h.unit());
        }
        return new Judgement(SeriesAnalytics.latest(run.reversed(), h.season()), null);
    }
}

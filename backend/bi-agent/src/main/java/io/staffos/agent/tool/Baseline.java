package io.staffos.agent.tool;

import io.staffos.common.OperationContext;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;

/**
 * Whether the data reaches back far enough for a comparison. A baseline that is only partly there
 * reads as a sharp rise, and one that is missing leaves the change blank without a reason.
 */
public final class Baseline {
    /** Days before the baseline that may hold the data showing that history goes back that far. */
    private static final int LOOKBACK = 31;

    private Baseline() {}

    /**
     * What is missing from a baseline.
     *
     * @param text e.g. 对比期（2026-08-01 ~ 2026-08-31）从 2026-08-17 才有数据
     * @param partial whether some of the baseline is there, so that a change was still calculated
     */
    public record Gap(String text, boolean partial) {}

    /**
     * What is missing from the baseline of a comparison; null when the data covers it. The start of
     * the data is looked up without the question's filters: a value that sold nothing for a while is
     * not missing data.
     *
     * @param r the result of the query, which holds the compared values
     */
    public static @Nullable Gap gap(
            QueryService queries,
            SemanticQuery query,
            String metric,
            String compare,
            QueryResult r,
            Scope scope) {
        ResolvedTime time = r.lineage().resolvedTime();
        ResolvedTime.Period base = time == null ? null : time.compare().get(compare);
        if (base == null) {
            return null;
        }
        LocalDate start = base.start();
        String period = "对比期（" + (start.equals(base.end()) ? "" : start + " ~ ") + base.end() + "）";
        if (hasData(run(queries, metric, null, start.minusDays(LOOKBACK), start, scope), metric)) {
            return !cut(query, r) && blank(r, metric, compare)
                    ? new Gap(period + (query.filters() == null ? "没有数据" : "没有符合条件的数据"), false)
                    : null;
        }
        QueryResult first = run(queries, metric, "day", start, base.end(), scope);
        return hasData(first, metric)
                ? new Gap(period + "从 " + first.rows().getFirst().get("period") + " 才有数据", true)
                : new Gap(period + "没有数据", false);
    }

    private record Check(String compare, String metric) {}

    /** 对比期缺数据时，变化率没有意义或算不出来，必须和数字一起说明。对比期完整时为空文本。 */
    public static String note(
            QueryService queries,
            SemanticQuery query,
            QueryResult r,
            SemanticModel model,
            Scope scope) {
        ResolvedTime time = r.lineage().resolvedTime();
        if (time == null || time.compare().isEmpty()) {
            return "";
        }
        List<Check> checks = new ArrayList<>();
        for (String compare : time.compare().keySet()) {
            for (MetricRef m : query.metrics()) {
                // 本期也没有数据时，回答已经说明。
                if (r.rows().isEmpty() || !empty(r, m.metric())) {
                    checks.add(new Check(compare, m.metric()));
                }
            }
        }
        if (checks.isEmpty()) {
            return "";
        }
        Map<Check, @Nullable Gap> results = evaluateChecks(queries, query, r, model, scope, checks);
        StringBuilder note = new StringBuilder();
        for (String compare : time.compare().keySet()) {
            Map<Gap, List<String>> gaps = new LinkedHashMap<>();
            for (MetricRef m : query.metrics()) {
                Gap gap = results.get(new Check(compare, m.metric()));
                if (gap != null) {
                    gaps.computeIfAbsent(gap, g -> new ArrayList<>())
                            .add(model.metric(m.metric()).map(Metric::name).orElse(m.metric()));
                }
            }
            String label = TimeSpec.POP.equals(compare) ? "环比" : Fmt.compare(compare);
            gaps.forEach((gap, names) ->
                    note.append(String.join("、", names))
                            .append("的")
                            .append(gap.text())
                            .append(gap.partial() ? "，" + label + "仅供参考。" : "，无法计算" + label + "。"));
        }
        return note.toString();
    }

    private static Map<Check, @Nullable Gap> evaluateChecks(
            QueryService queries,
            SemanticQuery query,
            QueryResult r,
            SemanticModel model,
            Scope scope,
            List<Check> checks) {
        Map<Check, @Nullable Gap> results = new LinkedHashMap<>();
        boolean fileBound =
                model.datasets().stream().anyMatch(io.staffos.semantic.model.Dataset::questionFile);
        if (checks.size() == 1 || fileBound) {
            for (Check c : checks) {
                results.put(c, gap(queries, query, c.metric(), c.compare(), r, scope));
            }
            return results;
        }
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Gap>> futures = new ArrayList<>(checks.size());
            for (Check c : checks) {
                futures.add(
                        pool.submit(
                                OperationContext.callable(() ->
                                        gap(queries, query, c.metric(), c.compare(), r, scope))));
            }
            for (int i = 0; i < checks.size(); i++) {
                results.put(checks.get(i), futures.get(i).get());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("对比期检查被中断", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("对比期检查失败", e.getCause());
        }
        return results;
    }

    /** 只看到部分分组时，没列出的分组可能有对比期数值，不下结论。 */
    private static boolean cut(SemanticQuery query, QueryResult r) {
        Integer limit = query.limit();
        return r.rowCount() > r.rows().size() || limit != null && r.rowCount() >= limit;
    }

    /** 每一行都没有对比期数值。 */
    private static boolean blank(QueryResult r, String metric, String compare) {
        String previous = metric + "_" + compare + "_prev";
        return !r.rows().isEmpty()
                && r.columns().stream().anyMatch(c -> c.name().equals(previous))
                && empty(r, previous);
    }

    private static boolean empty(QueryResult r, String column) {
        return r.rows().stream().allMatch(row -> row.get(column) == null);
    }

    private static boolean hasData(QueryResult r, String metric) {
        return !r.rows().isEmpty()
                && r.rows().getFirst().get(metric) instanceof Number n
                && n.doubleValue() != 0;
    }

    private static QueryResult run(
            QueryService queries,
            String metric,
            @Nullable String grain,
            LocalDate start,
            LocalDate end,
            Scope scope) {
        return queries.probe(
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(MetricRef.of(metric)),
                        List.of(),
                        List.of(),
                        null,
                        null,
                        new TimeSpec(
                                null, grain, TimeRange.absolute(start, end), List.of(), null, null),
                        grain == null ? List.of() : List.of(new OrderBy("period", false)),
                        grain == null ? null : 1,
                        null),
                scope);
    }
}

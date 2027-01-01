package io.staffos.monitor;

import io.staffos.analysis.SeriesAnalytics.Latest;
import io.staffos.common.Scope;
import io.staffos.monitor.AlertHistory.Judgement;
import io.staffos.monitor.ConditionGroup.Match;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.query.QueryRows;
import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryChecks;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.result.QueryResult;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Runs an alert rule's queries for one person and checks each value against the conditions. */
final class AlertEvaluator {
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final QueryService queries;
    private final AlertHistory history;

    AlertEvaluator(QueryService queries) {
        this.queries = queries;
        this.history = new AlertHistory(queries);
    }

    /**
     * One condition checked on one value.
     *
     * @param condition the condition
     * @param met whether it holds
     * @param base the comparison period's value (change conditions)
     * @param rate change rate (change conditions)
     * @param latest the value against its history (anomaly conditions)
     * @param reason why it could not be judged, or null
     */
    record Finding(
            Condition condition,
            boolean met,
            @Nullable Double base,
            @Nullable Double rate,
            @Nullable Latest latest,
            @Nullable String reason) {

        /** The figures behind the finding: the change, the normal range, or why there are none. */
        @Nullable String detail(OutputColumn metric) {
            if (reason != null) {
                return reason;
            }
            if (latest != null) {
                return "正常区间 "
                        + Values.cell(latest.low(), metric)
                        + " ~ "
                        + Values.cell(latest.high(), metric);
            }
            return rate == null
                    ? null
                    : Values.percent(rate) + "（对比期 " + Values.cell(base, metric) + "）";
        }
    }

    /**
     * One checked value.
     *
     * @param member value of the split dimension, or null without a split
     * @param value the period's value
     * @param findings what each condition found, in the rule's order
     * @param fired whether the conditions together hold
     * @param settled whether there was enough data to be sure of it
     */
    record Check(
            @Nullable String member,
            @Nullable Double value,
            List<Finding> findings,
            boolean fired,
            boolean settled) {

        List<Finding> met() {
            return findings.stream().filter(Finding::met).toList();
        }

        /** The first finding of a kind that holds, else null. */
        @Nullable Finding met(Condition.Kind kind) {
            return findings.stream()
                    .filter(f -> f.met() && f.condition().kind() == kind)
                    .findFirst()
                    .orElse(null);
        }

        /** Why the anomaly conditions could not be judged, or null when they were. */
        @Nullable String unjudged() {
            return findings.stream()
                    .filter(f -> f.condition().kind() == Condition.Kind.ANOMALY)
                    .map(Finding::reason)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null);
        }
    }

    /**
     * What a rule found for one person.
     *
     * @param checks values checked, largest first
     * @param metric the metric column (label, unit, format)
     * @param start first day of the period
     * @param end last day of the period
     * @param masked whether the split values are masked, so they cannot be used to query again
     */
    record Outcome(
            List<Check> checks,
            OutputColumn metric,
            LocalDate start,
            LocalDate end,
            boolean masked,
            @Nullable QueryQuality quality) {
        boolean held() {
            return quality != null && quality.held();
        }

        List<Check> fired() {
            return checks.stream().filter(Check::fired).toList();
        }
    }

    /** The semantic query of a rule. */
    SemanticQuery query(AlertSpec a) {
        ObjectNode q = mapper.createObjectNode();
        q.put("version", "semq/v1");
        q.putArray("metrics").add(a.metric());
        String split = a.splitBy();
        if (split != null) {
            q.putArray("dimensions").add(split);
            ArrayNode order = q.putArray("order_by");
            order.addObject().put("field", a.metric()).put("desc", true);
            q.put("limit", MonitorRules.MAX_SPLIT);
        }
        ObjectNode time = q.putObject("time");
        time.putObject("range").put("relative", a.grain().relative());
        List<String> compares = a.conditions().compares();
        if (!compares.isEmpty()) {
            ArrayNode compare = time.putArray("compare");
            compares.forEach(compare::add);
        }
        if (!a.where().isEmpty()) {
            ArrayNode and = q.putObject("filters").putArray("and");
            a.where()
                    .forEach((dim, values) -> {
                        ObjectNode leaf = and.addObject();
                        leaf.put("field", dim).put("op", "in");
                        ArrayNode v = leaf.putArray("value");
                        values.forEach(v::add);
                    });
        }
        return queries.parser().parse(mapper.writeValueAsString(q));
    }

    /** Every query of a rule, for checking it before it is saved. */
    List<SemanticQuery> queries(AlertSpec a) {
        return a.conditions().anomaly()
                ? List.of(query(a), history.query(a, List.of()))
                : List.of(query(a));
    }

    Outcome evaluate(AlertSpec a, Scope scope, LocalDate today) {
        try (var checks = QueryChecks.start()) {
            return evaluated(a, scope, today, checks);
        }
    }

    private Outcome evaluated(AlertSpec a, Scope scope, LocalDate today, QueryChecks trace) {
        // 分组数达到上限时仍逐个判断已读到的分组，但不能只看预览。
        QueryRows page = queries.page(query(a), scope);
        QueryResult r = page.result();
        OutputColumn metric =
                r.columns().stream()
                        .filter(c -> "metric".equals(c.role()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("No metric column"));
        Map<String, String> bases = new HashMap<>();
        for (OutputColumn c : r.columns()) {
            if ("compare_base".equals(c.role()) && c.compare() != null) {
                bases.put(c.compare(), c.name());
            }
        }
        OutputColumn member =
                r.columns().stream()
                        .filter(c -> "dimension".equals(c.role()))
                        .findFirst()
                        .orElse(null);
        LocalDate[] period = a.grain().period(today);
        Map<@Nullable Object, Judgement> judged = judge(a, scope, period[0], page, member);
        List<Check> checks = new ArrayList<>();
        for (Map<String, Object> row : page.pageRows()) {
            Double value = Values.toDouble(row.get(metric.name()));
            Object raw = member == null ? null : row.get(member.name());
            List<Finding> findings = new ArrayList<>();
            for (Condition c : a.conditions().items()) {
                if (c.kind() == Condition.Kind.ANOMALY) {
                    findings.add(anomaly(c, judged.get(raw)));
                } else {
                    String base = c.compare() == null ? null : bases.get(c.compare());
                    findings.add(
                            find(c, value, base == null ? null : Values.toDouble(row.get(base))));
                }
            }
            boolean fired =
                    a.conditions().match() == Match.ALL
                            ? findings.stream().allMatch(Finding::met)
                            : findings.stream().anyMatch(Finding::met);
            boolean settled =
                    a.conditions().match() == Match.ALL
                            ? fired
                                    || findings.stream()
                                            .anyMatch(f -> !f.met() && f.reason() == null)
                            : fired || findings.stream().allMatch(f -> f.reason() == null);
            checks.add(
                    new Check(
                            member == null ? null : String.valueOf(raw),
                            value,
                            findings,
                            fired,
                            settled));
        }
        boolean masked = member != null && !r.lineage().maskedFields().isEmpty();
        return new Outcome(
                checks, metric, period[0], period[1], masked, QueryChecks.initial(trace.probes()));
    }

    private Map<@Nullable Object, Judgement> judge(
            AlertSpec a,
            Scope scope,
            LocalDate start,
            QueryRows page,
            @Nullable OutputColumn member) {
        if (!a.conditions().anomaly() || page.pageRows().isEmpty()) {
            return Map.of();
        }
        List<@Nullable Object> members = new ArrayList<>();
        for (Map<String, Object> row : page.pageRows()) {
            members.add(member == null ? null : row.get(member.name()));
        }
        if (member != null && !page.result().lineage().maskedFields().isEmpty()) {
            // Masked values cannot be looked up again, and two of them may read the same.
            Map<@Nullable Object, Judgement> out = new HashMap<>();
            members.forEach(m -> out.put(m, new Judgement(null, "拆分维度已脱敏，无法读取历史数据")));
            return out;
        }
        return history.judge(a, scope, start, members);
    }

    private static Finding anomaly(Condition c, @Nullable Judgement j) {
        if (j == null) {
            return new Finding(c, false, null, null, null, AlertHistory.NO_VALUE);
        }
        Latest latest = j.latest();
        return new Finding(c, latest != null && c.holds(latest), null, null, latest, j.reason());
    }

    private static Finding find(Condition c, @Nullable Double value, @Nullable Double base) {
        Double rate = Condition.rate(value, base);
        String reason =
                value == null
                        ? AlertHistory.NO_VALUE
                        : c.kind() == Condition.Kind.CHANGE && rate == null ? "对比期没有可用数据" : null;
        return new Finding(c, c.holds(value, base), base, rate, null, reason);
    }
}

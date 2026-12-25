package io.staffos.agent.tool;

import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.review.Evidence;
import io.staffos.skill.BuiltinTools;
import java.util.List;
import java.util.Map;

/** Runs a semantic query: a full semq/v1 query in {@code query}, or a metric trend from params. */
public final class SemanticQueryTool implements AnalysisTool {
    private final QueryService queries;

    public SemanticQueryTool(QueryService queries) {
        this.queries = queries;
    }

    @Override
    public String name() {
        return BuiltinTools.SEMANTIC_QUERY;
    }

    @Override
    public ToolOutput run(ToolCall call) {
        SemanticQuery q;
        Object given = call.params().get("query");
        if (given instanceof String json) {
            q = queries.parser().parse(json);
        } else {
            Integer n = call.params().get("n") instanceof Number num ? num.intValue() : null;
            q =
                    new SemanticQuery(
                            SemanticQuery.VERSION,
                            null,
                            List.of(MetricRef.of(call.required("metric"))),
                            List.of(),
                            List.of(),
                            call.filters(),
                            null,
                            new TimeSpec(
                                    null,
                                    call.param("grain", "week"),
                                    TimeSpec.TimeRange.relative(
                                            call.param("range", "last_n_weeks"), n),
                                    List.of(),
                                    null,
                                    null),
                            List.of(),
                            null,
                            null);
        }
        QueryResult r = queries.execute(q, call.scope());
        Evidence evidence =
                new Evidence(
                        call.nodeId(),
                        "查询结果",
                        r.columns().stream().map(c -> c.name()).toList(),
                        r.rows(),
                        false,
                        r.lineage().queryFingerprint());
        return new ToolOutput(
                "查询返回 " + r.rowCount() + " 行",
                evidence,
                Map.of(
                        "result",
                        r,
                        "lineage",
                        r.lineage(),
                        "sql",
                        r.sql(),
                        "freshness",
                        r.freshness()),
                false);
    }
}

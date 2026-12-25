package io.staffos.agent.tool;

import io.staffos.query.gateway.SqlGateway;
import io.staffos.review.Evidence;
import io.staffos.skill.BuiltinTools;
import java.util.Map;

/** Exploratory SQL through the gateway; evidence is marked unverified. */
public final class SqlExploreTool implements AnalysisTool {
    private final SqlGateway gateway;

    public SqlExploreTool(SqlGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public String name() {
        return BuiltinTools.SQL_EXPLORE;
    }

    @Override
    public ToolOutput run(ToolCall call) {
        SqlGateway.GatewayResult r =
                gateway.execute(
                        call.required("sql"), call.param("dataSource", "warehouse"), call.scope());
        Evidence evidence =
                new Evidence(
                        call.nodeId(),
                        "探索式 SQL 结果",
                        r.columns(),
                        r.rows(),
                        true,
                        r.lineage().sqlHash());
        return new ToolOutput(
                "SQL 返回 " + r.rowCount() + " 行（未经语义校验）",
                evidence,
                Map.of("result", r, "lineage", r.lineage(), "sql", r.sql()),
                false);
    }
}

package io.staffos.skill;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Definitions of the platform's built-in analysis tools. Implementations live in the agent runtime;
 * the same definitions are exposed to models as tool callbacks and over MCP.
 */
public final class BuiltinTools implements ToolRegistry {
    public static final String SEMANTIC_QUERY = "semantic_query";
    public static final String METRIC_CHANGE = "metric_change";
    public static final String DIMENSION_DRILLDOWN = "dimension_drilldown";
    public static final String LAYERED_DRILLDOWN = "layered_drilldown";
    public static final String METRIC_PARTS = "metric_parts";
    public static final String EVENT_RECALL = "event_recall";
    public static final String WRITE_REPORT = "write_report";
    public static final String SQL_EXPLORE = "sql_explore";

    private static final Map<String, Object> DAY =
            Map.of("type", "string", "description", "yyyy-MM-dd; start and end replace range");
    private static final Map<String, Object> COUNT =
            Map.of("type", "integer", "description", "count, required for last_n_* ranges");

    private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();

    public BuiltinTools() {
        add(
                SEMANTIC_QUERY,
                "Run an semq/v1 semantic query. Calibers, permissions and dates are handled by the"
                        + " engine.",
                Map.of("query", Map.of("type", "object", "description", "semq/v1 query")),
                List.of("query"));
        add(
                METRIC_CHANGE,
                "Compare a metric between a period and its comparison period (wow, mom, yoy, dod,"
                        + " or pop for the period of equal length just before).",
                Map.of(
                        "metric",
                        str("metric key"),
                        "range",
                        str("relative range, e.g. last_week"),
                        "n",
                        COUNT,
                        "start",
                        DAY,
                        "end",
                        DAY,
                        "compare",
                        str("wow | mom | yoy | dod | pop")),
                List.of("metric"));
        add(
                DIMENSION_DRILLDOWN,
                "Break a metric's change down by one dimension and rank values by contribution.",
                Map.of(
                        "metric", str("metric key"),
                        "dimension", str("dimension key"),
                        "range", str("relative range"),
                        "n", COUNT,
                        "start", DAY,
                        "end", DAY,
                        "compare", str("wow | mom | yoy | dod | pop")),
                List.of("metric", "dimension"));
        add(
                LAYERED_DRILLDOWN,
                "Continue inside the value with the largest contribution, up to three layers. Runs"
                        + " after dimension_drilldown steps of the same plan.",
                Map.of(
                        "metric",
                        str("metric key"),
                        "range",
                        str("relative range"),
                        "n",
                        COUNT,
                        "start",
                        DAY,
                        "end",
                        DAY,
                        "compare",
                        str("wow | mom | yoy | dod | pop")),
                List.of("metric"));
        add(
                METRIC_PARTS,
                "Compare the inputs a ratio or composite metric is computed from, with each one's"
                        + " effect.",
                Map.of(
                        "metric", str("metric key"),
                        "range", str("relative range"),
                        "compare", str("wow | mom | yoy | dod")),
                List.of("metric"));
        add(
                EVENT_RECALL,
                "Find business events (campaigns, incidents, releases) that overlap a period and"
                        + " metric.",
                Map.of(
                        "metric",
                        str("metric key"),
                        "range",
                        str("relative range"),
                        "n",
                        COUNT,
                        "start",
                        DAY,
                        "end",
                        DAY),
                List.of("metric"));
        add(
                WRITE_REPORT,
                "Write the conclusion from earlier steps' evidence; every figure cites its"
                        + " evidence.",
                Map.of("metric", str("metric key"), "kind", str("attribution | weekly")),
                List.of("kind"));
        add(
                SQL_EXPLORE,
                "Run a read-only SQL query on registered tables under the user's permissions."
                        + " Results are marked unverified.",
                Map.of("sql", str("one SELECT statement"), "dataSource", str("data source key")),
                List.of("sql", "dataSource"));
    }

    private static Map<String, Object> str(String description) {
        return Map.of("type", "string", "description", description);
    }

    private void add(
            String name,
            String description,
            Map<String, Object> properties,
            List<String> required) {
        boolean readOnly = true;
        tools.put(
                name,
                new ToolDefinition(
                        name,
                        description,
                        Map.of("type", "object", "properties", properties, "required", required),
                        readOnly));
    }

    @Override
    public Optional<ToolDefinition> tool(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    @Override
    public Collection<ToolDefinition> tools() {
        return tools.values();
    }
}

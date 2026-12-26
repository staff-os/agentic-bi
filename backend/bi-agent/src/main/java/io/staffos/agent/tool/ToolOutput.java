package io.staffos.agent.tool;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.staffos.query.result.QueryChecks;
import io.staffos.query.result.QueryQuality;
import io.staffos.review.Evidence;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What a tool produced.
 *
 * @param summary one line for the user and for the plan view
 * @param evidence table the step produced, cited by the report
 * @param data structured results for downstream steps
 * @param halt stop the plan: remaining nodes are abandoned (e.g. no change to explain)
 */
public record ToolOutput(
        String summary,
        @Nullable Evidence evidence,
        Map<String, Object> data,
        boolean halt,
        @JsonIgnore List<QueryChecks.Probe> checks) {
    public ToolOutput(
            String summary, @Nullable Evidence evidence, Map<String, Object> data, boolean halt) {
        this(summary, evidence, data, halt, List.of());
    }

    public ToolOutput checked(List<QueryChecks.Probe> probes) {
        return new ToolOutput(summary, evidence, data, halt, probes);
    }

    public static List<QueryChecks.Probe> checks(Map<String, ToolOutput> outputs) {
        return outputs.values().stream()
                .flatMap(output -> output.checks().stream())
                .distinct()
                .toList();
    }

    public String progress() {
        return data.containsKey("report") ? "已汇总证据，等待核验" : summary;
    }

    public @Nullable QueryQuality quality() {
        return QueryChecks.initial(checks);
    }

    /** {@code data} 中证据表的含义，只交给审查。 */
    public static final String SHAPE = "shape";

    /** {@code data} 中只供审查核对、不随报告发布的证据。 */
    public static final String SUPPORTING = "supporting";

    /** {@code data} 中写成主要原因的事件，只交给审查。 */
    public static final String CAUSES = "causes";

    public ToolOutput {
        data = io.staffos.common.Copies.map(data);
        checks = List.copyOf(checks);
    }
}

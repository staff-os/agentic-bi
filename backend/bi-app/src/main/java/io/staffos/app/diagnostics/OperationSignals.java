package io.staffos.app.diagnostics;

import io.staffos.agent.event.EventType;
import io.staffos.agent.route.Intent;
import io.staffos.query.result.QueryResult;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 只留有界分类和版本号，禁止从展示文字推测意图或条件。 */
final class OperationSignals {
    record Facts(
            String intent,
            boolean analysis,
            long version,
            boolean choice,
            boolean edited,
            boolean truncated,
            String clarifyKind,
            @Nullable String parent,
            QuestionTrace.@Nullable Key trace) {}

    private String intent = "UNKNOWN";
    private boolean choice;
    private boolean edited;
    private boolean truncated;
    private String clarifyKind = "";
    long version;
    @Nullable String parent;

    void observe(String type, Map<String, Object> payload) {
        switch (type) {
            case EventType.USER_MESSAGE -> choice = payload.containsKey("choice");
            case EventType.INTENT -> {
                for (Intent route : Intent.values()) {
                    if (route.name().equals(payload.get("intent"))) {
                        intent = route.name();
                    }
                }
                if ("QUERY".equals(payload.get("next"))) {
                    intent = "QUERY";
                }
            }
            case EventType.ANSWER -> {
                edited = payload.containsKey("editedFrom");
                if (payload.get("result") instanceof QueryResult result) {
                    truncated = result.truncated();
                    version = result.lineage().modelVersion();
                }
            }
            case EventType.REPORT -> {
                if (payload.get("modelVersion") instanceof Number n) {
                    version = n.longValue();
                }
            }
            case EventType.CLARIFICATION ->
                    clarifyKind =
                            switch (String.valueOf(payload.get("kind"))) {
                                case "replace" -> "REPLACE";
                                case "append" -> "APPEND";
                                case "value" -> "VALUE";
                                case "dataset" -> "DATASET";
                                case "revise" -> "REVISE";
                                default -> "OTHER";
                            };
            default -> {
                /* 不识别的事件不进入统计。 */
            }
        }
    }

    Facts freeze(boolean analysis, QuestionTrace.@Nullable Key trace) {
        return new Facts(
                intent, analysis, version, choice, edited, truncated, clarifyKind, parent, trace);
    }
}

package io.staffos.agent.tool;

import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.TimeResolver;
import io.staffos.review.Evidence;
import io.staffos.semantic.model.BusinessEvent;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.BuiltinTools;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Recalls business events that overlap the period, concern the metric and do not contradict the
 * question's filters (an event scoped to 华南 is not recalled for a question about 华东).
 */
public final class EventRecallTool implements AnalysisTool {
    private final SemanticRepository semantics;
    private final EventMatcher matcher;

    public EventRecallTool(
            SemanticRepository semantics, TimeResolver time, PermissionEngine permissions) {
        this.semantics = semantics;
        this.matcher = new EventMatcher(permissions, time);
    }

    @Override
    public String name() {
        return BuiltinTools.EVENT_RECALL;
    }

    @Override
    public ToolOutput run(ToolCall call) {
        String metric = call.required("metric");
        TimeRange range = call.range();
        ResolvedTime t = matcher.period(range);
        var conditions = EventMatcher.Conditions.of(call.filters());
        List<Map<String, Object>> rows = new ArrayList<>();
        var model = semantics.current(call.scope());
        // 只看主指标的显著性，避免周报里其他指标的变化触发错误归因。
        var primary =
                call.upstream().values().stream()
                        .map(ToolOutput::data)
                        .filter(data ->
                                metric.equals(data.get("metric"))
                                        && data.containsKey("significant"))
                        .findFirst();
        boolean flat =
                primary.map(data -> Boolean.FALSE.equals(data.get("significant"))).orElse(false);
        boolean increasing =
                primary.map(data -> data.get("change") instanceof Number v && v.doubleValue() >= 0)
                        .orElse(false);
        if (!flat) {
            for (BusinessEvent e : matcher.direct(model, metric, call.scope(), range, conditions)) {
                if (!increasing || !"incident".equals(e.type())) {
                    rows.add(row(e));
                }
            }
            if (call.params().get("related") instanceof List<?> inputs && !inputs.isEmpty()) {
                List<String> keys = inputs.stream().map(String::valueOf).toList();
                for (BusinessEvent e :
                        matcher.related(model, metric, keys, call.scope(), range, conditions)) {
                    Map<String, Object> row = row(e);
                    row.put(
                            "via",
                            e.metrics().stream()
                                    .filter(keys::contains)
                                    .map(k -> model.metric(k).map(Metric::name).orElse(k))
                                    .toList());
                    rows.add(row);
                }
            }
        }
        List<String> columns =
                new ArrayList<>(
                        List.of(
                                "id",
                                "type",
                                "name",
                                "start",
                                "end",
                                "scope",
                                "source",
                                "confidence"));
        if (rows.stream().anyMatch(r -> r.containsKey("via"))) {
            columns.add("via");
        }
        Evidence evidence =
                new Evidence(
                        call.nodeId(),
                        "同期业务事件",
                        columns,
                        rows,
                        false,
                        "events:" + t.start() + ".." + t.end(),
                        Fmt.period(t));
        String summary =
                rows.isEmpty()
                        ? "同期没有召回到相关业务事件"
                        : "召回 "
                                + rows.size()
                                + " 个同期事件："
                                + rows.stream().map(r -> String.valueOf(r.get("name"))).toList();
        return new ToolOutput(summary, evidence, Map.of("events", rows), false);
    }

    private static Map<String, Object> row(BusinessEvent e) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", e.id());
        row.put("type", e.type());
        row.put("name", e.name());
        row.put("start", e.start().toString());
        row.put("end", e.end().toString());
        row.put("scope", e.scope());
        row.put("source", e.source());
        row.put("confidence", e.confidence());
        return row;
    }
}

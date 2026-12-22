package io.staffos.agent.tool;

import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.TimeResolver;
import io.staffos.review.Evidence;
import io.staffos.semantic.model.BusinessEvent;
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
  private final TimeResolver time;

  private final PermissionEngine permissions;

  public EventRecallTool(
      SemanticRepository semantics, TimeResolver time, PermissionEngine permissions) {
    this.permissions = permissions;
    this.semantics = semantics;
    this.time = time;
  }

  @Override
  public String name() {
    return BuiltinTools.EVENT_RECALL;
  }

  private static boolean compatible(
      BusinessEvent e, Map<String, List<String>> filters, Map<String, List<String>> excluded) {
    return filters.entrySet().stream()
            .allMatch(f -> {
              List<String> scoped = e.scope().get(f.getKey());
              return scoped == null || f.getValue().containsAll(scoped);
            })
        // 只影响被排除取值的事件与问题无关。
        && excluded.entrySet().stream()
            .noneMatch(f -> {
              List<String> scoped = e.scope().get(f.getKey());
              return scoped != null && f.getValue().containsAll(scoped);
            });
  }

  @Override
  public ToolOutput run(ToolCall call) {
    String metric = call.required("metric");
    String range = call.param("range", "last_week");
    ResolvedTime t =
        time.resolve(
            new TimeSpec(
                null, null, TimeSpec.TimeRange.relative(range, null), List.of(), null, null));
    Map<String, List<String>> filters = new LinkedHashMap<>();
    Map<String, List<String>> excluded = new LinkedHashMap<>();
    FilterNode f = call.filters();
    if (f != null) {
      for (FilterNode leaf : f.leaves()) {
        Object v = leaf.value();
        List<String> values = new ArrayList<>();
        if (v instanceof List<?> l) {
          l.forEach(x -> values.add(String.valueOf(x)));
        } else {
          values.add(String.valueOf(v));
        }
        boolean out = "ne".equals(leaf.op()) || "not_in".equals(leaf.op());
        (out ? excluded : filters).put(String.valueOf(leaf.field()), values);
      }
    }
    List<Map<String, Object>> rows = new ArrayList<>();
    var model = semantics.current();
    // 只看主指标的显著性，避免周报里其他指标的变化触发错误归因。
    var primary =
        call.upstream().values().stream()
            .map(ToolOutput::data)
            .filter(data -> metric.equals(data.get("metric")) && data.containsKey("significant"))
            .findFirst();
    boolean flat = primary.map(data -> Boolean.FALSE.equals(data.get("significant"))).orElse(false);
    boolean increasing =
        primary
            .map(data -> data.get("change") instanceof Number v && v.doubleValue() >= 0)
            .orElse(false);
    for (BusinessEvent e : model.events()) {
      if (flat
          || (increasing && "incident".equals(e.type()))
          || !permissions.allowsEvent(model, metric, call.scope(), e.scope())) {
        continue;
      }
      if (!e.overlaps(t.start(), t.end())) {
        continue;
      }
      if (!e.metrics().isEmpty() && !e.metrics().contains(metric)) {
        continue;
      }
      if (!compatible(e, filters, excluded)) {
        continue;
      }
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("id", e.id());
      row.put("type", e.type());
      row.put("name", e.name());
      row.put("start", e.start().toString());
      row.put("end", e.end().toString());
      row.put("scope", e.scope());
      row.put("source", e.source());
      row.put("confidence", e.confidence());
      rows.add(row);
    }
    Evidence evidence =
        new Evidence(
            call.nodeId(),
            "同期业务事件",
            List.of("id", "type", "name", "start", "end", "scope", "source", "confidence"),
            rows,
            false,
            "events:" + t.start() + ".." + t.end());
    String summary =
        rows.isEmpty()
            ? "同期没有召回到相关业务事件"
            : "召回 "
                + rows.size()
                + " 个同期事件："
                + rows.stream().map(r -> String.valueOf(r.get("name"))).toList();
    return new ToolOutput(summary, evidence, Map.of("events", rows), false);
  }
}

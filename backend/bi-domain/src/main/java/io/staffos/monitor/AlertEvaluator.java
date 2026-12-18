package io.staffos.monitor;

import io.staffos.common.Scope;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Runs an alert rule's query for one person and checks each value against the condition. */
final class AlertEvaluator {
  private final JsonMapper mapper = JsonMapper.builder().build();
  private final QueryService queries;

  AlertEvaluator(QueryService queries) {
    this.queries = queries;
  }

  /**
   * One checked value.
   *
   * @param member value of the split dimension, or null without a split
   * @param value the period's value
   * @param base the comparison period's value (change conditions)
   * @param rate change rate (change conditions)
   * @param fired whether the condition holds
   */
  record Check(
      @Nullable String member,
      @Nullable Double value,
      @Nullable Double base,
      @Nullable Double rate,
      boolean fired) {}

  /**
   * What a rule found for one person.
   *
   * @param checks values checked, largest first
   * @param metric the metric column (label, unit, format)
   * @param start first day of the period
   * @param end last day of the period
   */
  record Outcome(List<Check> checks, OutputColumn metric, LocalDate start, LocalDate end) {
    List<Check> fired() {
      return checks.stream().filter(Check::fired).toList();
    }
  }

  /** The semantic query of a rule. */
  SemanticQuery query(AlertSpec a) {
    ObjectNode q = mapper.createObjectNode();
    q.put("version", "sq/1");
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
    String cmp = a.condition().compare();
    if (a.condition().kind() == Condition.Kind.CHANGE && cmp != null) {
      time.putArray("compare").add(cmp);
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

  Outcome evaluate(AlertSpec a, Scope scope, LocalDate today) {
    QueryResult r = queries.execute(query(a), scope);
    OutputColumn metric =
        r.columns().stream()
            .filter(c -> "metric".equals(c.role()))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No metric column"));
    OutputColumn base =
        r.columns().stream().filter(c -> "compare_base".equals(c.role())).findFirst().orElse(null);
    OutputColumn member =
        r.columns().stream().filter(c -> "dimension".equals(c.role())).findFirst().orElse(null);
    List<Check> checks = new ArrayList<>();
    for (Map<String, Object> row : r.rows()) {
      Double value = Values.toDouble(row.get(metric.name()));
      Double prev = base == null ? null : Values.toDouble(row.get(base.name()));
      checks.add(
          new Check(
              member == null ? null : String.valueOf(row.get(member.name())),
              value,
              prev,
              Condition.rate(value, prev),
              a.condition().holds(value, prev)));
    }
    LocalDate[] period = a.grain().period(today);
    return new Outcome(checks, metric, period[0], period[1]);
  }
}

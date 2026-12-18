package io.staffos.metrics;

import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * How a caliber computes: what a draft edits. Exactly one of {@code aggregation}, {@code
 * numerator}+{@code denominator} or {@code expression} is set.
 *
 * @param aggregation the aggregate of a plain metric
 * @param numerator numerator of a ratio
 * @param denominator denominator of a ratio
 * @param filters predicates that are part of the definition
 * @param timeField dataset field the time range applies to; empty for a composite
 * @param additivity roll-up rule
 * @param expression arithmetic over atomic metric keys, for a composite metric
 */
public record Definition(
    @Nullable Aggregation aggregation,
    @Nullable Aggregation numerator,
    @Nullable Aggregation denominator,
    List<FieldFilter> filters,
    String timeField,
    Additivity additivity,
    @Nullable String expression) {

  public Definition {
    filters = filters == null ? List.of() : List.copyOf(filters);
    timeField = timeField == null ? "" : timeField;
    additivity = additivity == null ? Additivity.NON_ADDITIVE : additivity;
  }

  /** The definition of an existing caliber. */
  public static Definition of(MetricCaliber c) {
    return new Definition(
        c.aggregation(),
        c.numerator(),
        c.denominator(),
        c.filters(),
        c.timeField(),
        c.additivity(),
        c.expression());
  }

  /** A composite metric's definition. */
  public static Definition composite(String expression) {
    return new Definition(
        null, null, null, List.of(), "", Additivity.NON_ADDITIVE, expression.strip());
  }

  /** True for a composite metric. */
  public boolean composite() {
    return expression != null;
  }

  /** This definition as a caliber of {@code metric} on {@code dataset}. */
  public MetricCaliber toCaliber(
      String metric,
      int version,
      String dataset,
      String scenario,
      CaliberStatus status,
      @Nullable String approver) {
    return new MetricCaliber(
        metric + "@v" + version,
        metric,
        version,
        expression == null ? dataset : "",
        aggregation,
        numerator,
        denominator,
        filters,
        expression == null ? timeField : "",
        expression == null ? additivity : Additivity.NON_ADDITIVE,
        scenario,
        null,
        null,
        status,
        approver,
        expression);
  }
}

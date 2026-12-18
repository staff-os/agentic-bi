package io.staffos.dashboard;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;

/**
 * One step of a drill-down on a widget: the value clicked on a dimension and the finer dimension
 * the widget shows next.
 *
 * @param dimension the dimension the value was clicked on
 * @param value the clicked value
 * @param to the finer dimension to show; null picks the only child dimension available
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DrillStep(String dimension, String value, @Nullable String to) {

  /** The most steps a drill-down may take. */
  public static final int MAX_DEPTH = 3;

  /**
   * The drill-down a widget's data was computed with.
   *
   * @param path the steps, each with its child dimension resolved
   * @param at the dimension the widget now shows
   */
  public record Drill(java.util.List<DrillStep> path, String at) {
    public Drill {
      path = java.util.List.copyOf(path);
    }
  }
}

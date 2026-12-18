package io.staffos.agent;

import java.util.List;

/**
 * Changes the user makes to a proposed plan before confirming it.
 *
 * @param addDimensions dimensions to drill into as well
 * @param removeNodes nodes to drop
 */
public record PlanEdits(List<String> addDimensions, List<String> removeNodes) {
  public static final PlanEdits NONE = new PlanEdits(List.of(), List.of());

  public PlanEdits {
    addDimensions = io.staffos.common.Copies.list(addDimensions);
    removeNodes = io.staffos.common.Copies.list(removeNodes);
  }
}

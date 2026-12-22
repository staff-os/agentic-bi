package io.staffos.semantic.service;

import io.staffos.semantic.model.SemanticModel;
import java.util.function.UnaryOperator;

/**
 * Holds the current semantic model snapshot. Writers replace the snapshot atomically so readers
 * always see one consistent version.
 */
public interface SemanticRepository {

  /** The current snapshot. */
  SemanticModel current();

  /** The current snapshot in the words of one tenant; for reading only. */
  default SemanticModel current(String tenant) {
    return current().forTenant(tenant);
  }

  /**
   * Applies a change and publishes the result as the next version.
   *
   * @param change builds the next model from a builder seeded with the current one
   * @return the published snapshot
   */
  SemanticModel update(UnaryOperator<SemanticModel.Builder> change);
}

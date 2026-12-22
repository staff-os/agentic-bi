package io.staffos.evolution;

/** What a settlement card proposes to change. */
public enum CardType {
  /** A new caliber version for a metric. */
  METRIC_CALIBER,
  /** A new alias for a dimension value. */
  DIMENSION_VALUE_ALIAS,
  /** Another word for a metric. */
  METRIC_SYNONYM,
  /** Another word for a dimension. */
  DIMENSION_SYNONYM;

  /** Whether it adds a word, which is checked here, rather than changing a caliber. */
  public boolean addsWord() {
    return this != METRIC_CALIBER;
  }
}

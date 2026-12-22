package io.staffos.evolution;

/** Settlement card lifecycle. */
public enum CardStatus {
  /** Waits for a steward. */
  PENDING,
  /** Became a caliber draft; metric review decides. */
  VERIFYING,
  ACTIVE,
  REJECTED,
  /** Was in use and taken back. */
  REVOKED;

  /** Still waits for a decision. */
  public boolean open() {
    return this == PENDING || this == VERIFYING;
  }
}

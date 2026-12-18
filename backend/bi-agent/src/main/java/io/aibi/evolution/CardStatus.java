package io.aibi.evolution;

/** Settlement card lifecycle. */
public enum CardStatus {
  PENDING,
  VERIFYING,
  ACTIVE,
  REJECTED,
  ROLLED_BACK
}

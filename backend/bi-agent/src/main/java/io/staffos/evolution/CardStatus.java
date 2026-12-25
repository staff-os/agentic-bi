package io.staffos.evolution;

/** Settlement card lifecycle. */
public enum CardStatus {
  /** Waits for a steward. */
  PENDING,
  /** The caliber change is replayed and under review by another steward. */
  VERIFYING,
  /** The reviewer sent the caliber change back; its submitter can edit it in metric management. */
  DRAFT,
  ACTIVE,
  REJECTED,
  ROLLED_BACK
}

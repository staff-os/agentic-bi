package io.staffos.evolution;

/** Settlement card lifecycle. */
public enum CardStatus {
    /** Waits for a steward. */
    PENDING,
    /** The caliber change is replayed and under review by another steward. */
    VERIFYING,
    /**
     * Under review, but no longer the change the card describes and replayed: its submitter edited it
     * or the metric's caliber moved on. Only metric management shows what would be approved.
     */
    REVISED,
    /** The reviewer sent the caliber change back; its submitter can edit it in metric management. */
    DRAFT,
    ACTIVE,
    REJECTED,
    ROLLED_BACK
}

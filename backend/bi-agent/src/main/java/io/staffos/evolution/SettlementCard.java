package io.staffos.evolution;

import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A proposed change to the semantic layer, detected in a conversation. Nothing changes until a data
 * steward confirms it; caliber changes are then replayed and approved by a second steward.
 *
 * @param id card id
 * @param type what it changes
 * @param title one line for the review queue
 * @param proposal the change (metric and filters, or dimension, value and alias)
 * @param evidence the user's words that prompted it; empty once their conversation is deleted
 * @param proposedBy user id
 * @param status lifecycle state
 * @param confirmedBy the steward who confirmed or rejected it; may not approve the caliber change
 * @param caliber id of the caliber version submitted for review once confirmed
 * @param replay replay report for caliber changes
 * @param createdAt when it was detected
 * @param tenant tenant of the conversation; only its stewards see the card, because the evidence
 *     and the replayed questions are its users' words
 */
public record SettlementCard(
        String id,
        CardType type,
        String title,
        Map<String, Object> proposal,
        String evidence,
        String proposedBy,
        CardStatus status,
        @Nullable String confirmedBy,
        @Nullable String caliber,
        @Nullable ReplayReport replay,
        Instant createdAt,
        String tenant) {
    public SettlementCard {
        proposal = io.staffos.common.Copies.map(proposal);
    }

    /** A copy as decided by {@code steward}. */
    SettlementCard decided(
            CardStatus next,
            String steward,
            @Nullable String caliberId,
            @Nullable ReplayReport report) {
        return new SettlementCard(
                id,
                type,
                title,
                proposal,
                evidence,
                proposedBy,
                next,
                steward,
                caliberId,
                report,
                createdAt,
                tenant);
    }

    /** A copy that shows where the review of its caliber change stands. */
    SettlementCard shown(CardStatus next) {
        return new SettlementCard(
                id,
                type,
                title,
                proposal,
                evidence,
                proposedBy,
                next,
                confirmedBy,
                caliber,
                replay,
                createdAt,
                tenant);
    }
}

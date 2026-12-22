package io.staffos.evolution;

import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A proposed change to the semantic layer, detected in a conversation. Nothing changes until a data
 * steward confirms it; caliber changes are also replayed before activation.
 *
 * @param id card id
 * @param type what it changes
 * @param title one line for the review queue
 * @param proposal the change (metric and filters, or dimension, value and alias)
 * @param evidence the user's words that prompted it
 * @param proposedBy user id
 * @param status lifecycle state
 * @param caliber draft caliber id once confirmed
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
    @Nullable String caliber,
    @Nullable ReplayReport replay,
    Instant createdAt,
    String tenant) {
  public SettlementCard {
    proposal = io.staffos.common.Copies.map(proposal);
  }

  SettlementCard with(CardStatus s, @Nullable String caliberId, @Nullable ReplayReport report) {
    return new SettlementCard(
        id, type, title, proposal, evidence, proposedBy, s, caliberId, report, createdAt, tenant);
  }
}

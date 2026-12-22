package io.staffos.evolution;

import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A proposed change to the semantic layer, detected in conversations. Nothing changes until a data
 * steward confirms it: an alias after it was checked against known questions, a caliber change by
 * going through metric review.
 *
 * @param id card id
 * @param type what it changes
 * @param title one line for the review queue
 * @param proposal the change (metric and filters, or dimension, value and alias)
 * @param evidence the latest words that prompted it; null once those conversations are deleted
 * @param people how many users said it
 * @param times in how many conversations it was said
 * @param proposedBy who said it first
 * @param status lifecycle state
 * @param caliber the caliber draft made from it
 * @param check what the last check found; aliases only
 * @param reviewedBy who last decided on it
 * @param reviewNote why, in the reviewer's words
 * @param createdAt when it was detected
 * @param updatedAt last change, for optimistic updates
 * @param tenant tenant of the conversations; only its stewards see the card, because the evidence
 *     and the checked questions are its users' words
 */
public record SettlementCard(
    String id,
    CardType type,
    String title,
    Map<String, Object> proposal,
    @Nullable String evidence,
    int people,
    int times,
    String proposedBy,
    CardStatus status,
    @Nullable String caliber,
    @Nullable CheckReport check,
    @Nullable String reviewedBy,
    @Nullable String reviewNote,
    Instant createdAt,
    Instant updatedAt,
    String tenant) {
  public SettlementCard {
    proposal = io.staffos.common.Copies.map(proposal);
  }

  /** One value of the proposal as text. */
  String get(String key) {
    return String.valueOf(proposal.get(key));
  }

  SettlementCard checked(CheckReport report, Instant at) {
    return new SettlementCard(
        id,
        type,
        title,
        proposal,
        evidence,
        people,
        times,
        proposedBy,
        status,
        caliber,
        report,
        reviewedBy,
        reviewNote,
        createdAt,
        at,
        tenant);
  }

  SettlementCard drafted(String caliberId, String by, Instant at) {
    return moved(CardStatus.VERIFYING, caliberId, by, null, at);
  }

  SettlementCard decided(CardStatus next, @Nullable String by, @Nullable String note, Instant at) {
    return moved(next, caliber, by, note, at);
  }

  private SettlementCard moved(
      CardStatus next,
      @Nullable String caliberId,
      @Nullable String by,
      @Nullable String note,
      Instant at) {
    return new SettlementCard(
        id,
        type,
        title,
        proposal,
        evidence,
        people,
        times,
        proposedBy,
        next,
        caliberId,
        check,
        by,
        note,
        createdAt,
        at,
        tenant);
  }
}

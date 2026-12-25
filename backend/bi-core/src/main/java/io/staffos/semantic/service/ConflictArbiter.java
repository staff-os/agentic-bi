package io.staffos.semantic.service;

import java.util.Objects;

/**
 * Decides how an incoming fact relates to the stored one: equal content is ignored, a clearly more
 * confident claim supersedes, two evidenced claims that disagree are marked as contradicting, and
 * everything else goes to a person.
 */
public final class ConflictArbiter {
    /** Confidence lead needed to overwrite without review. */
    public static final double SUPERSEDE_MARGIN = 0.2;

    /** Arbitration outcome. */
    public enum Outcome {
        NOOP,
        SUPERSEDE,
        CONTRADICTS,
        PENDING_REVIEW
    }

    /**
     * A fact about one key.
     *
     * @param key subject, e.g. {@code metric:gmv}
     * @param value content signature
     * @param confidence 0..1
     * @param hasEvidence whether the claim cites evidence
     */
    public record Claim(String key, String value, double confidence, boolean hasEvidence) {}

    /** Arbitrates {@code incoming} against {@code existing}; null existing means a new key. */
    public Outcome decide(Claim existing, Claim incoming) {
        if (existing == null) {
            return Outcome.SUPERSEDE;
        }
        if (!existing.key().equals(incoming.key())) {
            throw new IllegalArgumentException("Claims are about different keys");
        }
        if (Objects.equals(existing.value(), incoming.value())) {
            return Outcome.NOOP;
        }
        if (incoming.confidence() - existing.confidence() >= SUPERSEDE_MARGIN) {
            return Outcome.SUPERSEDE;
        }
        if (existing.hasEvidence() && incoming.hasEvidence()) {
            return Outcome.CONTRADICTS;
        }
        return Outcome.PENDING_REVIEW;
    }
}

package io.staffos.semantic.model;

import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A question and the semantic query a person verified for it. Used as few-shot examples and as a
 * regression set when calibers change.
 *
 * <p>A metric may be shared by every tenant, the words of a question are not: an entry a steward
 * added belongs to that tenant and is neither matched for nor shown to any other. Entries of the
 * deployed YAML catalog have no tenant and are shared.
 *
 * @param id stable id
 * @param question question text
 * @param questionHash hash of the normalized question; one example per hash
 * @param query the verified semantic query as JSON
 * @param metrics metric keys the query references
 * @param dimensions dimension keys the query references
 * @param verifiedBy who verified it
 * @param hitCount times it was used
 * @param lastVerified when it was last verified
 * @param status active, needs review after a referenced caliber changed, or disabled by a steward
 * @param tenant the tenant whose steward added it; null for the shared catalog, which is also how
 *     snapshots written before entries had an owner are read
 */
public record VerifiedQuery(
        String id,
        String question,
        String questionHash,
        String query,
        List<String> metrics,
        List<String> dimensions,
        String verifiedBy,
        long hitCount,
        Instant lastVerified,
        VerifiedQueryStatus status,
        @Nullable String tenant) {

    public VerifiedQuery {
        metrics = io.staffos.common.Copies.list(metrics);
        dimensions = io.staffos.common.Copies.list(dimensions);
    }

    /** Whether users of the tenant may hit or see this entry. */
    public boolean visibleTo(String viewer) {
        return tenant == null || tenant.equals(viewer);
    }

    public boolean disabled() {
        return status == VerifiedQueryStatus.DISABLED;
    }

    public VerifiedQuery withStatus(VerifiedQueryStatus next) {
        return with(verifiedBy, hitCount, lastVerified, next);
    }

    /** Marked for review because a metric it uses changed. A disabled entry stays disabled. */
    public VerifiedQuery flagged() {
        return disabled() ? this : withStatus(VerifiedQueryStatus.NEEDS_REVIEW);
    }

    /** In use again after somebody checked its result. */
    public VerifiedQuery confirmed(String by, Instant at) {
        return with(by, hitCount, at, VerifiedQueryStatus.ACTIVE);
    }

    public VerifiedQuery hit() {
        return with(verifiedBy, hitCount + 1, lastVerified, status);
    }

    private VerifiedQuery with(String by, long hits, Instant at, VerifiedQueryStatus next) {
        return new VerifiedQuery(
                id, question, questionHash, query, metrics, dimensions, by, hits, at, next, tenant);
    }
}

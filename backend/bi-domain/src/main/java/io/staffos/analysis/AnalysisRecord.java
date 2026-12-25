package io.staffos.analysis;

import java.time.Instant;

/**
 * A saved analysis.
 *
 * @param id analysis id
 * @param tenant tenant
 * @param owner who saved it; only they change it
 * @param title title, unique per owner
 * @param description what it is for
 * @param layout what was picked
 * @param shared whether everyone in the tenant may open it
 * @param createdAt when it was first saved
 * @param updatedAt when it last changed, for optimistic locking
 */
public record AnalysisRecord(
        String id,
        String tenant,
        String owner,
        String title,
        String description,
        AnalysisLayout layout,
        boolean shared,
        Instant createdAt,
        Instant updatedAt) {

    public AnalysisRecord {
        description = description == null ? "" : description;
    }

    /** A copy with new content and time. */
    public AnalysisRecord edited(
            String title, String description, AnalysisLayout layout, Instant at) {
        return new AnalysisRecord(
                id, tenant, owner, title, description, layout, shared, createdAt, at);
    }

    /** A copy shared or unshared. */
    public AnalysisRecord sharing(boolean shared, Instant at) {
        return new AnalysisRecord(
                id, tenant, owner, title, description, layout, shared, createdAt, at);
    }
}

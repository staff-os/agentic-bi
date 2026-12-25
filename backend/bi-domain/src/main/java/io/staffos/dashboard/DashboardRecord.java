package io.staffos.dashboard;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A stored dashboard: the draft its owner edits and the version viewers see.
 *
 * @param id id ({@code db_} + random)
 * @param tenant tenant
 * @param owner creator, who may edit it
 * @param visibility who may view the published version
 * @param draft the draft
 * @param published the published version, or null
 * @param publishedVersion how many times it was published
 * @param publishedAt last publish
 * @param publishedBy last publisher
 * @param status draft, published or changed
 * @param createdAt created
 * @param updatedBy last editor
 * @param updatedAt last edit
 * @param version optimistic lock version
 */
public record DashboardRecord(
        String id,
        String tenant,
        String owner,
        Visibility visibility,
        DashboardSpec draft,
        @Nullable DashboardSpec published,
        int publishedVersion,
        @Nullable Instant publishedAt,
        @Nullable String publishedBy,
        Status status,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        long version) {

    /** Who may view the published version besides the owner and admins. */
    public enum Visibility {
        PRIVATE,
        TENANT
    }

    /** Lifecycle. */
    public enum Status {
        DRAFT,
        PUBLISHED,
        CHANGED
    }

    /** The version viewers see: the published one, or the draft before the first publish. */
    public DashboardSpec visible() {
        DashboardSpec p = published;
        return p != null ? p : draft;
    }

    public DashboardRecord withDraft(DashboardSpec next, String by, Instant at) {
        return new DashboardRecord(
                id,
                tenant,
                owner,
                visibility,
                next,
                published,
                publishedVersion,
                publishedAt,
                publishedBy,
                published == null ? Status.DRAFT : Status.CHANGED,
                createdAt,
                by,
                at,
                version);
    }

    public DashboardRecord withPublished(String by, Instant at) {
        return new DashboardRecord(
                id,
                tenant,
                owner,
                visibility,
                draft,
                draft,
                publishedVersion + 1,
                at,
                by,
                Status.PUBLISHED,
                createdAt,
                by,
                at,
                version);
    }

    public DashboardRecord withVisibility(Visibility v, String by, Instant at) {
        return new DashboardRecord(
                id,
                tenant,
                owner,
                v,
                draft,
                published,
                publishedVersion,
                publishedAt,
                publishedBy,
                status,
                createdAt,
                by,
                at,
                version);
    }
}

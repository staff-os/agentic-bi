package io.staffos.modeling;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A stored dataset: the draft being edited and, once published, the version the semantic layer
 * uses.
 *
 * @param key dataset key
 * @param tenant owning tenant
 * @param draft the current draft
 * @param published the last published version, or null
 * @param publishedVersion how many times it was published (0 = never)
 * @param publishedAt when it was last published
 * @param publishedBy who published it
 * @param status draft, published, changed (published with unpublished edits) or failed
 * @param lastError why loading the published version failed at startup
 * @param createdBy creator
 * @param createdAt created
 * @param updatedBy last editor
 * @param updatedAt last edit
 * @param version optimistic lock version
 */
public record DatasetRecord(
        String key,
        String tenant,
        DatasetSpec draft,
        @Nullable DatasetSpec published,
        int publishedVersion,
        @Nullable Instant publishedAt,
        @Nullable String publishedBy,
        Status status,
        @Nullable String lastError,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        long version) {

    /** Lifecycle of a stored dataset. */
    public enum Status {
        DRAFT,
        PUBLISHED,
        CHANGED,
        FAILED
    }

    /** 单表和整库入口使用相同的未发布初始状态。 */
    static DatasetRecord initial(String tenant, String user, DatasetSpec spec, Instant now) {
        return new DatasetRecord(
                spec.key(),
                tenant,
                spec,
                null,
                0,
                null,
                null,
                Status.DRAFT,
                null,
                user,
                now,
                user,
                now,
                0);
    }

    /** The record after a draft save. */
    public DatasetRecord withDraft(DatasetSpec next, String by, Instant at) {
        Status s = published == null ? Status.DRAFT : Status.CHANGED;
        if (status == Status.FAILED) {
            s = Status.FAILED;
        }
        return new DatasetRecord(
                key,
                tenant,
                next,
                published,
                publishedVersion,
                publishedAt,
                publishedBy,
                s,
                lastError,
                createdBy,
                createdAt,
                by,
                at,
                version);
    }

    /** The record after a successful publish. */
    public DatasetRecord withPublished(DatasetSpec spec, String by, Instant at) {
        return new DatasetRecord(
                key,
                tenant,
                spec,
                spec,
                publishedVersion + 1,
                at,
                by,
                Status.PUBLISHED,
                null,
                createdBy,
                createdAt,
                by,
                at,
                version);
    }

    /** The record with a load failure (or with the failure cleared when {@code error} is null). */
    public DatasetRecord withLoadResult(@Nullable String error) {
        Status s;
        if (error != null) {
            s = Status.FAILED;
        } else if (published == null) {
            s = Status.DRAFT;
        } else {
            s = draft.equals(published) ? Status.PUBLISHED : Status.CHANGED;
        }
        return new DatasetRecord(
                key,
                tenant,
                draft,
                published,
                publishedVersion,
                publishedAt,
                publishedBy,
                s,
                error,
                createdBy,
                createdAt,
                updatedBy,
                updatedAt,
                version);
    }
}

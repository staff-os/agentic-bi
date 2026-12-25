package io.staffos.permission;

import io.staffos.query.acl.DatasetPolicy;
import java.time.Instant;

/**
 * The stored permissions of one dataset.
 *
 * @param tenant tenant id
 * @param dataset dataset key
 * @param policy the permissions
 * @param version optimistic lock version; 0 for a dataset that has never had any
 * @param updatedBy last editor
 * @param updatedAt last edit
 */
public record PolicyRecord(
        String tenant,
        String dataset,
        DatasetPolicy policy,
        long version,
        String updatedBy,
        Instant updatedAt) {}

package io.staffos.semantic.model;

import java.time.Instant;

/**
 * Provenance linking a semantic object (dataset calculated field or metric caliber) back to the
 * production SQL or view node from which it was extracted.
 *
 * @param sourceType CUSTOM_SQL_DATASET, SYNCED_VIEW, or REFERENCE_SQL
 * @param sourceReference view name, dataset key, or reference SQL label
 * @param sourceSqlHash 16-char SHA-256 prefix of the canonicalized source SQL
 * @param nodeFingerprint 16-char SHA-256 prefix of the canonicalized AST node
 * @param extractedAt UTC timestamp when the rule was extracted
 */
public record RuleProvenance(
        String sourceType,
        String sourceReference,
        String sourceSqlHash,
        String nodeFingerprint,
        Instant extractedAt) {}

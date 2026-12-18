package io.staffos.semantic.model;

import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import java.time.Instant;
import java.util.List;

/**
 * A question and the semantic query a person verified for it. Used as few-shot examples and as a
 * regression set when calibers change.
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
 * @param status active, or needs review after a referenced caliber changed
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
    VerifiedQueryStatus status) {

  public VerifiedQuery {
    metrics = io.staffos.common.Copies.list(metrics);
    dimensions = io.staffos.common.Copies.list(dimensions);
  }

  public VerifiedQuery withStatus(VerifiedQueryStatus next) {
    return new VerifiedQuery(
        id,
        question,
        questionHash,
        query,
        metrics,
        dimensions,
        verifiedBy,
        hitCount,
        lastVerified,
        next);
  }

  public VerifiedQuery hit() {
    return new VerifiedQuery(
        id,
        question,
        questionHash,
        query,
        metrics,
        dimensions,
        verifiedBy,
        hitCount + 1,
        lastVerified,
        status);
  }
}

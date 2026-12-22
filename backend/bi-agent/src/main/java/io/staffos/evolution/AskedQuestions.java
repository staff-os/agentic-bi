package io.staffos.evolution;

import java.time.Instant;
import java.util.List;

/**
 * What users of a tenant asked lately. The words are for counting only: stewards never see them.
 */
@FunctionalInterface
public interface AskedQuestions {

  /** Answered questions in words that stand on their own, latest first. */
  List<String> since(String tenant, Instant time, int limit);
}

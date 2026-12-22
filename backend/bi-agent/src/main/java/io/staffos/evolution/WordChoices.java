package io.staffos.evolution;

import io.staffos.semantic.model.BusinessTerm;
import java.time.Instant;
import java.util.List;

/** What users picked after being told that a word in their question is not known. */
public interface WordChoices {

  /**
   * One such choice. The question itself stays out of it: nobody offered it for review.
   *
   * @param sessionId the conversation
   * @param userId who asked
   * @param word the word nobody knew
   * @param kind what was being looked for
   * @param picked name of the metric or dimension the user picked
   * @param at when
   */
  record Choice(
      String sessionId,
      String userId,
      String word,
      BusinessTerm.Kind kind,
      String picked,
      Instant at) {}

  /** Tenants with a choice since a time. */
  List<String> tenants(Instant since);

  /** A tenant's choices since a time, latest first. */
  List<Choice> choices(String tenant, Instant since, int limit);
}

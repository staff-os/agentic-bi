package io.aibi.agent.nlq;

import io.aibi.query.protocol.SemanticQuery;
import java.util.List;

/** Result of understanding a question. */
public sealed interface ParseOutcome {

  /**
   * The question became a query.
   *
   * @param query the query
   * @param frame what was recognized
   * @param source rule, model or verified-query
   */
  record Understood(SemanticQuery query, QuestionFrame frame, String source)
      implements ParseOutcome {}

  /**
   * More information is needed.
   *
   * @param question what to ask the user
   * @param options ready-made answers, each a full question the user can send back
   */
  record Clarify(String question, List<String> options) implements ParseOutcome {
    public Clarify {
      options = io.aibi.common.Copies.list(options);
    }
  }
}

package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;

/** Turns a question into an sq/1 query, or asks for clarification. */
public interface QuestionParser {
  ParseOutcome parse(String question, SemanticModel model, Scope scope);

  /** 在每次请求中选择模型，空标识使用当前场景的默认配置。 */
  default ParseOutcome parse(
      String question,
      SemanticModel model,
      Scope scope,
      Turn turn,
      String modelId,
      boolean analysis) {
    return parse(question, model, scope, turn);
  }

  /**
   * Parses a message of a conversation: with the previous answer's frame a follow-up is merged into
   * it, and a clarification choice settles what was ambiguous. Parsers without context support read
   * the message on its own.
   */
  default ParseOutcome parse(String question, SemanticModel model, Scope scope, Turn turn) {
    return parse(question, model, scope);
  }
}

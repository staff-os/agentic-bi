package io.aibi.agent.nlq;

import io.aibi.common.Scope;
import io.aibi.semantic.model.SemanticModel;

/** Turns a question into an sq/1 query, or asks for clarification. */
public interface QuestionParser {
  ParseOutcome parse(String question, SemanticModel model, Scope scope);
}

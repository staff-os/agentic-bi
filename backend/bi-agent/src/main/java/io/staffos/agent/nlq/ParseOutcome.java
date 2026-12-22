package io.staffos.agent.nlq;

import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.BusinessTerm;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Result of understanding a question. */
public sealed interface ParseOutcome {

  /**
   * The question became a query.
   *
   * @param query the query
   * @param frame what was recognized
   * @param source rule, model or verified-query
   * @param followUp what a follow-up kept from the previous answer and what it changed; null for a
   *     new question
   */
  record Understood(
      SemanticQuery query,
      QuestionFrame frame,
      String source,
      @Nullable FollowUp followUp,
      @Nullable String engine)
      implements ParseOutcome {
    public Understood(
        SemanticQuery query, QuestionFrame frame, String source, @Nullable FollowUp followUp) {
      this(query, frame, source, followUp, null);
    }

    public Understood(SemanticQuery query, QuestionFrame frame, String source) {
      this(query, frame, source, null);
    }
  }

  /**
   * How a follow-up relates to the previous answer, as condition labels.
   *
   * @param inherited conditions kept from the previous answer
   * @param changed conditions this message brought
   * @param removed conditions this message took away
   */
  record FollowUp(List<String> inherited, List<String> changed, List<String> removed) {
    public FollowUp {
      inherited = io.staffos.common.Copies.list(inherited);
      changed = io.staffos.common.Copies.list(changed);
      removed = io.staffos.common.Copies.list(removed);
    }
  }

  /**
   * A word the catalog lacks.
   *
   * @param word the word
   * @param kind what it seems to name
   */
  record Unrecognized(String word, BusinessTerm.Kind kind) {}

  /**
   * More information is needed.
   *
   * @param question what to ask the user
   * @param kind how a choice is applied: {@code replace} (the text becomes the option's value),
   *     {@code append} (the value is added as the metric) or {@code value} (the text is read as a
   *     value of the chosen dimension)
   * @param text the ambiguous words, or the whole message for {@code append}
   * @param options the choices
   * @param modelMayAnswer the rules understood the condition but cannot express it; a model's query
   *     that does may be used instead
   * @param unrecognized the one word that is not in the catalog, when that is why; null otherwise
   */
  record Clarify(
      String question,
      String kind,
      String text,
      List<Option> options,
      boolean modelMayAnswer,
      @Nullable Unrecognized unrecognized)
      implements ParseOutcome {
    public Clarify(String question, String kind, String text, List<Option> options) {
      this(question, kind, text, options, false, null);
    }

    /** The same question with other choices. */
    public Clarify withOptions(List<Option> next) {
      return new Clarify(question, kind, text, next, modelMayAnswer, unrecognized);
    }

    public Clarify {
      options = io.staffos.common.Copies.list(options);
    }

    /**
     * One choice.
     *
     * @param label what the button says
     * @param value metric name, dimension key or replacement text
     */
    public record Option(String label, String value) {}

    /** Each choice written out as a full question, for clients that only send text. */
    public List<String> questions(String original) {
      return options.stream()
          .map(o -> Turn.rewrite(original, new Turn.Choice(kind, text, o.value(), o.label())))
          .toList();
    }
  }
}

package io.staffos.agent.nlq;

import io.staffos.query.protocol.SemanticQuery;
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
                SemanticQuery query,
                QuestionFrame frame,
                String source,
                @Nullable FollowUp followUp) {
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

    /** 仅用于服务端聚合，不向客户端返回影子候选或统计标记。 */
    record Recall(String mode, HintResolver.Status status, boolean changed) {}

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
     * @param reason why a question limited to one dataset was not answered; for evaluation only
     */
    record Clarify(
            String question,
            String kind,
            String text,
            List<Option> options,
            boolean modelMayAnswer,
            @com.fasterxml.jackson.annotation.JsonIgnore @Nullable Recall recall,
            @com.fasterxml.jackson.annotation.JsonIgnore @Nullable Unclear reason)
            implements ParseOutcome {
        public Clarify(
                String question,
                String kind,
                String text,
                List<Option> options,
                boolean modelMayAnswer) {
            this(question, kind, text, options, modelMayAnswer, null, null);
        }

        public Clarify observed(Recall decision) {
            return new Clarify(question, kind, text, options, modelMayAnswer, decision, reason);
        }

        public Clarify because(Unclear why) {
            return new Clarify(question, kind, text, options, modelMayAnswer, recall, why);
        }

        public Clarify(String question, String kind, String text, List<Option> options) {
            this(question, kind, text, options, false);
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

        /** 修订只将原句送回本地草稿。它不是能直接重放的问数选项。 */
        public List<Option> actions(String original) {
            return "revise".equals(kind) ? List.of(new Option("编辑原问题", original)) : options;
        }

        /** Each choice written out as a full question, for clients that only send text. */
        public List<String> questions(String original) {
            return options.stream()
                    .map(o ->
                            Turn.rewrite(
                                    original, new Turn.Choice(kind, text, o.value(), o.label())))
                    .toList();
        }
    }
}

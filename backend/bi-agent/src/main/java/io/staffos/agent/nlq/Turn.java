package io.staffos.agent.nlq;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a message is understood against.
 *
 * @param previous the frame of the conversation's latest answer; null for a new question
 * @param choice the option picked on a clarification, if the message answers one
 * @param lost whether the only questions so far were asked back, so there are no conditions to keep
 */
public record Turn(@Nullable QuestionFrame previous, @Nullable Choice choice, boolean lost) {
    /** A question without context. */
    public static final Turn NEW = new Turn(null, null);

    public Turn(@Nullable QuestionFrame previous, @Nullable Choice choice) {
        this(previous, choice, false);
    }

    /**
     * An option picked on a clarification.
     *
     * @param kind replace, append or value (see {@link ParseOutcome.Clarify})
     * @param text the ambiguous words
     * @param value the chosen metric name, dimension key or replacement text
     * @param label what the button said
     */
    public record Choice(
            String kind, String text, String value, String label, @JsonIgnore List<Choice> prior) {
        public Choice(String kind, String text, String value, String label) {
            this(kind, text, value, label, List.of());
        }

        public Choice {
            prior = io.staffos.common.Copies.list(prior);
        }

        /** 指标原名也可能是另一个指标的别名。只有唯一且仍允许查询的正式名称才能消歧。 */
        public boolean selectsMetric(SemanticModel model, Scope scope) {
            return ("replace".equals(kind) || "append".equals(kind))
                    && value.equals(label)
                    && model.metrics().stream()
                                    .filter(m -> m.name().equals(value))
                                    .filter(m -> SemanticSearch.queryable(model, m, scope))
                                    .limit(2)
                                    .count()
                            == 1;
        }
    }

    /** 最新点选优先，仅沿用服务端从本题先前澄清恢复的选择。 */
    java.util.stream.Stream<Choice> selections() {
        return choice == null
                ? java.util.stream.Stream.empty()
                : java.util.stream.Stream.concat(
                        java.util.stream.Stream.of(choice), choice.prior().stream());
    }

    /** The message with a replace or append choice written into it. */
    public static String rewrite(String message, @Nullable Choice c) {
        if (c == null) {
            return message;
        }
        return switch (c.kind()) {
            case "replace" ->
                    message.contains(c.text()) ? message.replace(c.text(), c.value()) : message;
            case "append" -> message.strip() + "的" + c.value();
            case "value" ->
                    message.contains(c.text())
                            ? message.replace(c.text(), c.label() + c.text())
                            : message;
            default -> message;
        };
    }
}

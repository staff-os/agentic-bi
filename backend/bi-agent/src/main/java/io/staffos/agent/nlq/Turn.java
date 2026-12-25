package io.staffos.agent.nlq;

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
    public record Choice(String kind, String text, String value, String label) {}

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

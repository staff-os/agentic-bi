package io.staffos.monitor;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The content of an inbox message: blocks to show and actions to offer.
 *
 * @param blocks content
 * @param actions buttons
 */
public record MessageBody(List<MessageBlock> blocks, List<MessageAction> actions) {
    public MessageBody {
        blocks = List.copyOf(blocks);
        actions = List.copyOf(actions);
    }

    /**
     * One piece of content.
     *
     * @param type {@code kpi}, {@code table}, {@code text} or {@code note}
     * @param title widget or section title
     * @param text the figure line (kpi), the text (text) or the explanation (note)
     * @param columns column labels (table)
     * @param rows formatted cells (table)
     */
    public record MessageBlock(
            String type,
            @Nullable String title,
            @Nullable String text,
            List<String> columns,
            List<List<String>> rows) {
        public MessageBlock {
            columns = List.copyOf(columns);
            rows = rows.stream().map(List::copyOf).toList();
        }

        public static MessageBlock kpi(String title, String text) {
            return new MessageBlock("kpi", title, text, List.of(), List.of());
        }

        public static MessageBlock table(
                String title, List<String> columns, List<List<String>> rows) {
            return new MessageBlock("table", title, null, columns, rows);
        }

        public static MessageBlock text(@Nullable String title, String text) {
            return new MessageBlock("text", title, text, List.of(), List.of());
        }

        public static MessageBlock note(@Nullable String title, String text) {
            return new MessageBlock("note", title, text, List.of(), List.of());
        }
    }

    /**
     * A button on the message.
     *
     * @param kind {@code open_dashboard}, {@code ask}, {@code open_item} or {@code rate_analysis}
     * @param label button text
     * @param target dashboard id, question or item id
     */
    public record MessageAction(String kind, String label, String target) {}

    /** Plain text for e-mail. */
    public String plain() {
        StringBuilder b = new StringBuilder();
        for (MessageBlock k : blocks) {
            if (k.title() != null) {
                b.append(k.title());
                b.append(k.type().equals("table") ? "\n" : "：");
            }
            if (k.text() != null) {
                b.append(k.text()).append('\n');
            }
            if (!k.rows().isEmpty()) {
                b.append("  ").append(String.join(" | ", k.columns())).append('\n');
                k.rows().forEach(r -> b.append("  ").append(String.join(" | ", r)).append('\n'));
            }
            b.append('\n');
        }
        return b.toString().strip();
    }
}

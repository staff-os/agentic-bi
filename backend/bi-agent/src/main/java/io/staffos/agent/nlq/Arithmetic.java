package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Sums, differences and products of two metrics, and ratios that {@link Ratio} does not take, e.g.
 * GMV减去退款金额 or GMV/订单数/退款金额. A frame has no place for them, and listing both figures would read as
 * an answer, so the user is told.
 *
 * @param said the calculation in the user's words
 * @param listed the question with the metrics listed instead, which can be answered
 */
record Arithmetic(String said, String listed) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    /** Stands for each character of a metric name; not used in text. */
    private static final char NAME = '\uE000';

    /** What may follow a metric's name and still mean the metric. */
    static final String MEASURED = "(?:金额|总额|总量|数量)?";

    static final String METRIC = NAME + "+" + MEASURED;

    /** Up to a few characters that are neither a break nor a metric. */
    static final String GAP = "[^，,。；;、\\s" + NAME + "]";

    /** Between two metrics. Words may be followed by a period, as in 除以上周GMV; signs may not. */
    private static final Pattern BETWEEN =
            Pattern.compile(
                    METRIC
                            + LEXICON.expand(
                                    "\\s*(?:(?<word>除以|比上(?![上个]*[周月年季期次])|{{arithmetic.operator}})(?=(?<far>")
                            + GAP
                            + "{0,6}"
                            + NAME
                            + "+))|(?<sign>[/／÷×*＊+＋\\-－−加减乘比])(?=(?<near>\\s*(?:全部|所有|整体|总)?的?"
                            + NAME
                            + "+)))");

    /** A follow-up that goes on calculating with the previous answer: 除以订单数呢. */
    private static final Pattern GOES_ON =
            Pattern.compile(
                    LEXICON.expand(
                                    "^\\s*(?:那么?|再|然后)?\\s*(?<op>除以|{{arithmetic.compare}}|[/／÷×*＊－−\\-])\\s*")
                            + METRIC
                            + "\\s*(?:呢|是多少|多少)?[？?]?\\s*$");

    /** After two metrics: GMV和订单数之比. */
    private static final Pattern AFTER =
            Pattern.compile(
                    METRIC
                            + "\\s*[和与跟及同]\\s*"
                            + GAP
                            + "{0,6}"
                            + METRIC
                            + "\\s*(?<op>之[比和差积商]|的?(?:比值|差额|差值|乘积)|的[差商积](?![\\p{IsHan}&&[^是有为]])"
                            + "|相[除减加乘]|加起来)");

    private static final Pattern BY_NUMBER =
            Pattern.compile(METRIC + "(?<op>\\s*[×*＊÷]\\s*[0-9]+(?:\\.[0-9]+)?)");

    /**
     * The first calculation in a question, or null.
     *
     * @param plain the question with metric names blanked out, as long as the question
     */
    static @Nullable Arithmetic find(String question, String plain) {
        String marked = mark(question, plain);
        Matcher first = BETWEEN.matcher(marked);
        if (first.find()) {
            int end = Math.max(first.end("far"), first.end("near"));
            return new Arithmetic(question.substring(first.start(), end), listed(question, marked));
        }
        Matcher on = GOES_ON.matcher(marked);
        if (on.find()) {
            return new Arithmetic(
                    question.strip(), "也看看" + question.substring(on.end("op")).strip());
        }
        for (Pattern p : List.of(AFTER, BY_NUMBER)) {
            Matcher m = p.matcher(marked);
            if (m.find()) {
                String rest =
                        question.substring(0, m.start("op")) + question.substring(m.end("op"));
                return new Arithmetic(question.substring(m.start(), m.end()), rest);
            }
        }
        return null;
    }

    /** GMV/订单数/退款金额 reads GMV和订单数和退款金额. */
    private static String listed(String question, String marked) {
        StringBuilder out = new StringBuilder();
        Matcher m = BETWEEN.matcher(marked);
        int from = 0;
        while (m.find()) {
            String op = m.group("word") != null ? "word" : "sign";
            out.append(question.substring(from, m.start(op)).stripTrailing()).append("和");
            from = m.end(op);
            while (from < question.length() && question.charAt(from) == ' ') {
                from++;
            }
        }
        return out.append(question.substring(from)).toString();
    }

    /** The question with each character of a metric name replaced by {@link #NAME}. */
    static String mark(String question, String plain) {
        StringBuilder s = new StringBuilder(question);
        for (int i = 0; i < Math.min(question.length(), plain.length()); i++) {
            if (!Character.isWhitespace(question.charAt(i)) && plain.charAt(i) == ' ') {
                s.setCharAt(i, NAME);
            }
        }
        return s.toString();
    }
}

package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Words of a question that nothing recognized. Leaving out 新客 in 上周新客的GMV would show everybody's
 * GMV, so such words are asked about. Everyday words that do not change the figures are ignored.
 */
final class Leftover {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    /**
     * An unread word.
     *
     * @param at where it starts
     */
    record Word(int at, String text, @Nullable Metric target) {
        Word(int at, String text) {
            this(at, text, null);
        }
    }

    /** Calculations over a metric that cannot be asked for yet. */
    private static final Pattern COMPUTED =
            Pattern.compile(
                    "人均|周均|月均|平均值?|均值|中位数|贡献[度率]|(?:增|降|涨|跌)(?:速|幅)|增长率|变化率|目标(?:完成率|达成率)?|完成率|达成率");

    /** 只清理已识别的对话语法。短语按长度优先，词内的限定不能被子串吞掉。 */
    private static final Vocabulary DISCOURSE = Vocabulary.of("discourse");

    private static final Pattern EVERYDAY =
            Pattern.compile(
                    "(?:"
                            + DISCOURSE.keys("filler").stream()
                                    .flatMap(k -> DISCOURSE.terms(k).stream())
                                    .distinct()
                                    .sorted(
                                            java.util.Comparator.comparingInt(String::length)
                                                    .reversed())
                                    .map(Leftover::everyday)
                                    .collect(java.util.stream.Collectors.joining("|"))
                            + ")(?!率)",
                    Pattern.CASE_INSENSITIVE);

    /** 「报告厅」「业务员」「图书」是另一个词，不能只当作报告、业务和图，否则剩下的一个字会被漏掉。 */
    private static String everyday(String word) {
        String token = Pattern.quote(word);
        if (DISCOURSE.is("qualifier.reason", word)) {
            return token + "(?!个?数)";
        }
        return DISCOURSE.is("qualifier.blocked", word) ? token + "(?![厅会员线部组处队店仓库书纸片册])" : token;
    }

    /** 「高不高」一类评价不改变统计范围。 */
    static final Pattern EVAL_QUESTION = Pattern.compile("([高低多少大小好行稳])不\\1");

    private static final Pattern TOKEN =
            Pattern.compile("(?:[\\p{IsHan}A-Za-z0-9_%％]|(?<=[0-9])[./:](?=[0-9]))+");
    private static final String EDGES = "的地得在里内有和与及按各每个是为看从到给把将都还再也只那这了吗呢吧啊呀哦嘛我你请让用以之且但并或又名位";

    /** 不能忽略的单字限定或计量词，例如「未支付订单数」「GMV率」。 */
    private static final Pattern NARROWING =
            Pattern.compile("[未非无净毛](?=\\s)|[率额费价税量]|[退卖]了?|[有无]效");

    /** An exclusion of something that is not a known value, e.g. 不含周末. */
    private static final Pattern LEFT_OUT =
            Pattern.compile(LEXICON.expand("(?<![解免扣去清])除(?!以)[了去开]?|{{exclude.action}}|[以之除]外"));

    private static final Pattern LEFT_OUT_SPAN =
            Pattern.compile("除(?:(?!以外|之外|外).)*(?:以外|之外|外)|[^，,的\\s）)]*?(?=的|[，,\\s）)]|$)");

    private static final Pattern WHOLE = Pattern.compile("到[账货店期]|有效|用户");

    private Leftover() {}

    /** An exclusion nothing recognized, or null. */
    static @Nullable Word leftOut(String question, String unread) {
        Matcher m = LEFT_OUT.matcher(unread);
        if (!m.find()) {
            return null;
        }
        Matcher span = LEFT_OUT_SPAN.matcher(question).region(m.start(), question.length());
        String text = span.lookingAt() && span.end() >= m.end() ? span.group() : m.group();
        return new Word(m.start(), text);
    }

    /**
     * The first calculation asked for that cannot be done, or null.
     *
     * @param compared whether the period to compare with is known, which is all that 增速 needs
     */
    static @Nullable String computed(String unread, boolean compared) {
        Matcher m = COMPUTED.matcher(unread);
        while (m.find()) {
            if (!compared || !rate(m.group())) {
                return m.group();
            }
        }
        return null;
    }

    /** Whether a calculation is a change that only lacks the period to compare with. */
    static boolean rate(String word) {
        return word.matches("[增降涨跌][速幅]|增长率|变化率");
    }

    /**
     * @param unread the question with everything recognized blanked out
     */
    static List<Word> words(String unread) {
        String s = EVERYDAY.matcher(unread).replaceAll(m -> " ".repeat(m.group().length()));
        s = EVAL_QUESTION.matcher(s).replaceAll(m -> " ".repeat(m.group().length()));
        List<Word> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(s);
        while (m.find()) {
            int from = m.start();
            int to = m.end();
            while (from < to
                    && EDGES.indexOf(s.charAt(from)) >= 0
                    && !(s.charAt(from) == '地' && named(s, from, to))
                    && !WHOLE.matcher(s).region(from, to).lookingAt()) {
                from++;
            }
            while (to > from && EDGES.indexOf(s.charAt(to - 1)) >= 0 && !classified(s, from, to)) {
                to--;
            }
            Matcher narrowing =
                    NARROWING.matcher(unread).region(from, m.end()).useTransparentBounds(true);
            if (to - from < 2 && narrowing.lookingAt()) {
                out.add(new Word(from, narrowing.group()));
            } else if (to - from >= 2 || to > from && restricts(s, from)) {
                out.add(new Word(from, s.substring(from, to)));
            }
        }
        return out;
    }

    /** 「地推」「地铁」里的地不是助词，去掉后只剩一个字，会被当作没有意义而漏掉条件。 */
    private static boolean named(String s, int from, int to) {
        return to - from >= 2 && EDGES.indexOf(s.charAt(from + 1)) < 0;
    }

    /** 单个数字和单个汉字也是条件，漏掉「5所医院」里的 5 或「猫的诊疗费」里的猫会多给结果。 */
    private static boolean restricts(String s, int at) {
        char c = s.charAt(at);
        if (!Character.isIdeographic(c)) {
            return Character.isDigit(c);
        }
        char next = at + 1 < s.length() ? s.charAt(at + 1) : ' ';
        char before = at > 0 ? s.charAt(at - 1) : ' ';
        String word = String.valueOf(c);
        if (before == '为') {
            return true;
        }
        if (DISCOURSE.is("particle.level", word)) {
            // 「比上周高」是比较，「等级是高的」是取值。
            return before == '是' && next == '的';
        }
        if (DISCOURSE.is("particle.action", word)) {
            // 「花多少钱」只说动作，「花的销售额」可能是品类。
            return next == '的' || next == '、';
        }
        return next != '了' && !DISCOURSE.is("particle.single", word);
    }

    /** 「席位」里的位和「基地」里的地不能当成虚词删掉，否则两字专名只剩一个字。 */
    private static boolean classified(String s, int from, int to) {
        char last = s.charAt(to - 1);
        return (last == '位' || last == '名' || last == '地')
                && to - from >= 2
                && s.substring(to - 2, to - 1).matches("\\p{IsHan}")
                && !s.substring(from, to - 1).matches("[一二两三四五六七八九十几哪每各这那多]+");
    }

    /** 没有指标时，「出了多少台」里的单字也可能在说要看什么，比 {@link #words} 更严格，只放过日常用语和虚词。 */
    static boolean anything(String unread) {
        String s = EVERYDAY.matcher(unread).replaceAll(" ");
        return EVAL_QUESTION
                .matcher(s)
                .replaceAll(" ")
                .codePoints()
                .anyMatch(c -> Character.isLetterOrDigit(c) && EDGES.indexOf(c) < 0 && c != '分');
    }
}

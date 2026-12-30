package io.staffos.agent.nlq;

import io.staffos.agent.nlq.Extra.RowLimit;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 对单条记录的数值条件，例如「充电量超过50度的订单有多少」。它和「充电量超过5000的城市」写法相近、含义不同，因此只在条件后面紧跟记录名称，或者整句没有任何分组时才这样理解。
 *
 * @param text 去掉这些条件后的问题，长度不变
 * @param named 条件后面写明了是哪种记录
 */
record RowConditions(RecordTable table, String text, List<RowLimit> limits, boolean named) {
    private static final Vocabulary LEXICON = Vocabulary.of("requirements");

    private static final String AMOUNT = "(" + Amounts.NUMBER + ")";
    private static final String UNIT = "([\\p{IsHan}A-Za-z]{1,3}?)??";
    private static final String NEXT = LEXICON.expand("(?=\\s*(?:{{row.join}}|、|，|,|以上|以下|及以|$))");
    private static final Pattern CLOSED =
            Pattern.compile("^\\s*(?:(?:且|并且|而且|同时|以及|、|，|,)[^，,。？?]{1,20}?)?的.*", Pattern.DOTALL);

    static List<RowConditions> find(
            String question, List<RecordTable> tables, List<String> dimensions) {
        List<RowConditions> out = new ArrayList<>();
        if (!question.matches("(?s).*[0-9零一二两三四五六七八九十百千万亿].*")) {
            return out;
        }
        for (RecordTable t : tables) {
            RowConditions r = read(question, t, dimensions);
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    private record Name(String text, RecordTable.Measure measure) {}

    private static @Nullable RowConditions read(
            String question, RecordTable t, List<String> dimensions) {
        List<Name> names = new ArrayList<>();
        t.measures().forEach(m -> m.names().forEach(n -> names.add(new Name(n, m))));
        names.sort(Comparator.comparingInt((Name n) -> n.text().length()).reversed());
        StringBuilder rest = new StringBuilder(question);
        List<RowLimit> limits = new ArrayList<>();
        int last = -1;
        for (Name n : names) {
            String name = "(?:单[笔次条]|每[单笔次条])?" + Pattern.quote(n.text()) + "\\s*(?:是|为|在)?\\s*";
            for (Pattern p :
                    List.of(
                            Pattern.compile(name + Limits.OP + AMOUNT + "\\s*" + UNIT + NEXT),
                            Pattern.compile(
                                    name + AMOUNT + "\\s*" + UNIT + "\\s*(及?以上|及?以下)" + NEXT),
                            Pattern.compile(
                                    name
                                            + "(?:介于)?"
                                            + AMOUNT
                                            + "\\s*"
                                            + UNIT
                                            + "\\s*[到至~～-]\\s*"
                                            + AMOUNT
                                            + "\\s*"
                                            + UNIT
                                            + "\\s*(?:之间)?"
                                            + NEXT))) {
                Matcher m = p.matcher(rest);
                while (m.find()) {
                    List<RowLimit> read = limits(m, n, t.nouns().getFirst());
                    if (read.isEmpty()) {
                        return null;
                    }
                    limits.addAll(read);
                    last = Math.max(last, m.end());
                    Conditions.blank(rest, m.start(), m.end());
                    m = p.matcher(rest);
                }
            }
        }
        if (limits.isEmpty()) {
            return null;
        }
        String after = rest.substring(last);
        boolean named = named(after, t, dimensions);
        return named || CLOSED.matcher(after).matches()
                ? new RowConditions(t, rest.toString(), limits, named)
                : null;
    }

    /** 「充电量超过50度的场站的订单数」限制的是场站，中间不能隔着分组。 */
    private static boolean named(String after, RecordTable t, List<String> dimensions) {
        String nouns = t.nouns().stream().map(Pattern::quote).collect(Collectors.joining("|"));
        Matcher m = Pattern.compile("^([^，,。？?]{0,24}?)(?:" + nouns + ")").matcher(after);
        return m.find() && dimensions.stream().noneMatch(d -> m.group(1).contains(d));
    }

    private static List<RowLimit> limits(Matcher m, Name n, String noun) {
        RecordTable.Measure f = n.measure();
        if (m.groupCount() == 4) {
            String high = m.group(4);
            BigDecimal from = amount(m.group(1), m.group(2) == null ? high : m.group(2), n);
            BigDecimal to = amount(m.group(3), high, n);
            return from == null || to == null || from.compareTo(to) > 0
                    ? List.of()
                    : List.of(
                            new RowLimit(f.field(), n.text(), noun, "gte", from, f.unit()),
                            new RowLimit(f.field(), n.text(), noun, "lte", to, f.unit()));
        }
        boolean before = Limits.op(m.group(1)) != null;
        BigDecimal value = amount(m.group(before ? 2 : 1), m.group(before ? 3 : 2), n);
        String op =
                before
                        ? Limits.op(m.group(1))
                        : m.group(3).endsWith("以上")
                                ? "gte"
                                : m.group(3).startsWith("及") ? "lte" : "lt";
        return value == null || op == null
                ? List.of()
                : List.of(new RowLimit(f.field(), n.text(), noun, op, value, f.unit()));
    }

    /** 换算到字段单位；说的单位与字段对不上时返回 null，不猜测。 */
    private static @Nullable BigDecimal amount(String digits, @Nullable String said, Name n) {
        BigDecimal v = Amounts.read(digits);
        if (v == null || said == null || said.isBlank()) {
            return v == null || !digits.matches(".*[万亿].*")
                    ? v
                    : v.divide(Threshold.scale(n.measure().unit().strip()), MathContext.DECIMAL64);
        }
        String from = RecordWords.unit(said);
        String to = RecordWords.unit(n.measure().unit());
        if (from.equals(to)
                || to.isEmpty() && from.equals("元") && n.text().matches(".*(?:费用?|额|款|价|成本|收入)$")) {
            return v;
        }
        BigDecimal sixty = BigDecimal.valueOf(60);
        return switch (from + ">" + to) {
            case "小时>分钟", "分钟>秒" -> v.multiply(sixty);
            case "分钟>小时", "秒>分钟" -> v.divide(sixty, MathContext.DECIMAL64);
            case "元>万元" -> v.movePointLeft(4);
            case "吨>千克", "公里>米" -> v.movePointRight(3);
            case "千克>吨", "米>公里" -> v.movePointLeft(3);
            default -> null;
        };
    }

    /**
     * 这样理解是否成立。
     *
     * @param lists 答案是否按分组或时间列出
     */
    boolean fits(List<String> metrics, boolean lists, SemanticModel model) {
        return table.holds(metrics, model) && (named || !lists);
    }
}

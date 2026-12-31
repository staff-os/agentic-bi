package io.staffos.modeling;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.CountUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 拆解列注释。业务库的注释常把名称、计量单位和状态码写在一起，例如「支付状态：0-未支付 1-已支付」「运费（元）」。
 *
 * @param name 去掉单位和取值说明后的名称，没有注释时为空
 * @param unit 计量单位，没有写明时为空
 * @param codes 取值与含义，按注释中的顺序
 */
record ColumnComment(String name, String unit, List<Code> codes) {
    /** 状态码及其含义。 */
    record Code(String value, String label) {}

    private static final int MAX_NAME = 32;
    private static final int MAX_CODES = 50;

    /** 只承认常见计量单位，括号里的其他说明保留在名称中交给管理员判断。 */
    private static final Vocabulary TERMS = Vocabulary.of("measures");

    private static final Pattern UNIT =
            Pattern.compile(
                    "\\s*[（(\\[【]\\s*(?:"
                            + TERMS.rx("marker.unit")
                            + "\\s*[:：]?\\s*)?("
                            + TERMS.rxGroup("unit")
                            + ")\\s*[)）\\]】]\\s*$",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern PIECE =
            Pattern.compile("^(.{1,32}?)\\s*[（(\\[【]\\s*([\\p{IsHan}]{1,2})\\s*[)）\\]】]$");

    private static final Pattern CODE =
            Pattern.compile(
                    "([A-Za-z0-9_]{1,24})\\s*(?:[-=:：~～]|->|→|\\.|、(?=\\p{IsHan}))\\s*"
                            + "([\\p{IsHan}A-Za-z][\\p{IsHan}A-Za-z/（）()]{0,19})");

    /** 「支付方式（1微信 2支付宝）」省略了连接符。序号须从 0 或 1 起逐一递增，避免把数量当成取值。 */
    private static final Pattern GLUED =
            Pattern.compile("([0-9]{1,2})(\\p{IsHan}[\\p{IsHan}A-Za-z]{0,9})");

    private static final String GLUED_LIST =
            "(?:[0-9]{1,2}\\p{IsHan}[\\p{IsHan}A-Za-z]{0,9}[\\s,，、;；|/]*){2,50}";

    private static final Pattern GLUED_CODES =
            Pattern.compile(
                    "^([^0-9]{1,32}?)\\s*(?:[（(\\[【]\\s*(%s)[)）\\]】]|[:：\\s]\\s*(%s))$"
                            .formatted(GLUED_LIST, GLUED_LIST));

    private static final Pattern SEPARATOR = Pattern.compile("[\\s:：（(\\[【,，;；|]+");

    /** 只有计量词被列名和括号单位重复声明时，才接受词表外的短量词。 */
    private static final Pattern REPEATED_UNIT =
            Pattern.compile("^(.{1,28}?([\\p{IsHan}]{1,2})数)\\s*[（(\\[【]\\s*\\2\\s*[)）\\]】]$");

    static ColumnComment measure(@Nullable String remarks) {
        var known = of(remarks);
        if (remarks == null || !known.unit().isEmpty() || !known.codes().isEmpty()) {
            return known;
        }
        var repeated = REPEATED_UNIT.matcher(remarks.strip());
        if (repeated.matches()
                && !TERMS.pattern("count.excluded").matcher(repeated.group(2)).find()) {
            return new ColumnComment(repeated.group(1), repeated.group(2), List.of());
        }
        return known;
    }

    static ColumnComment of(@Nullable String remarks) {
        if (remarks == null || remarks.isBlank()) {
            return new ColumnComment("", "", List.of());
        }
        String text = remarks.strip();
        List<Code> codes = codes(text);
        if (!codes.isEmpty()) {
            int at = first(text);
            String name = text.substring(0, at).replaceAll("[\\s:：（(\\[【,，;；|]+$", "").strip();
            return new ColumnComment(shorten(name), "", codes);
        }
        ColumnComment glued = glued(text);
        if (glued != null) {
            return glued;
        }
        Matcher unit = UNIT.matcher(text);
        if (unit.find() && unit.start() > 0) {
            return new ColumnComment(
                    shorten(text.substring(0, unit.start()).strip()), unit.group(1), List.of());
        }
        var piece = PIECE.matcher(text);
        if (piece.matches() && CountUnit.recognized(piece.group(2))) {
            return new ColumnComment(piece.group(1).strip(), piece.group(2), List.of());
        }
        return new ColumnComment(shorten(text), "", List.of());
    }

    /** 至少两组取值才当作状态码，避免把「A-B 类」一类名称误拆。 */
    private static List<Code> codes(String text) {
        List<Code> out = new ArrayList<>();
        int from = first(text);
        if (from <= 0) {
            return List.of();
        }
        Matcher m = CODE.matcher(text).region(from, text.length());
        while (m.find() && out.size() <= MAX_CODES) {
            String value = m.group(1);
            String label = m.group(2).replaceAll("[）)]+$", "");
            if (label.isEmpty() || out.stream().anyMatch(c -> c.value().equals(value))) {
                return List.of();
            }
            out.add(new Code(value, label));
        }
        boolean labels = out.stream().map(Code::label).distinct().count() == out.size();
        return out.size() >= 2 && labels ? List.copyOf(out) : List.of();
    }

    private static @Nullable ColumnComment glued(String text) {
        Matcher list = GLUED_CODES.matcher(text);
        if (!list.matches()) {
            return null;
        }
        List<Code> out = new ArrayList<>();
        Matcher m = GLUED.matcher(list.group(2) == null ? list.group(3) : list.group(2));
        while (m.find()) {
            int value = Integer.parseInt(m.group(1));
            int expected = out.isEmpty() ? value : Integer.parseInt(out.getLast().value()) + 1;
            String label = m.group(2);
            if (value != expected
                    || out.isEmpty() && value > 1
                    || TERMS.meaning("unit", label).length() > 0
                    || CountUnit.recognized(label)
                    || out.stream().anyMatch(c -> c.label().equals(label))) {
                return null;
            }
            out.add(new Code(m.group(1), label));
        }
        return out.size() < 2
                ? null
                : new ColumnComment(shorten(list.group(1).strip()), "", List.copyOf(out));
    }

    /** 第一组取值的位置，名称与取值之间必须有分隔符。 */
    private static int first(String text) {
        Matcher m = CODE.matcher(text);
        while (m.find()) {
            if (m.start() > 0
                    && SEPARATOR.matcher(text.substring(m.start() - 1, m.start())).matches()) {
                return m.start();
            }
        }
        return -1;
    }

    private static String shorten(String name) {
        return name.length() > MAX_NAME ? name.substring(0, MAX_NAME) : name;
    }
}

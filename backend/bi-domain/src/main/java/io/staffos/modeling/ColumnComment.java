package io.staffos.modeling;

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
    private static final Pattern UNIT =
            Pattern.compile(
                    "\\s*[（(\\[【]\\s*(?:单位\\s*[:：]?\\s*)?((?:人民币|百|千|万|百万|千万|亿)?元|美元|港币|欧元|美金|港元|人民币|CNY|RMB|USD|EUR|HKD|[%％‰]"
                        + "|千克|公斤|kg|克|g|吨|t|升|L|毫升|ml|立方米?|m³|平方米|平米|㎡|公里|千米|km|米|m|厘米|cm|毫米|mm"
                        + "|千瓦时|kwh|度|千瓦|kw|兆瓦时|mwh|小时|h|分钟|分|min|秒|s|毫秒|ms|天|日|月|年|岁|周岁|个月"
                        + "|件|个|晚|间夜|间|席|台|套|箱|盒|瓶|包|只|条|张|份|笔|单|次|人|人次|户|家|辆|车次|吨公里"
                        + "|节|课时|堂|本|册|部|架|支|枚|粒|片|根|双|把|卷|批|床|股|头|棵|株|幅|块)\\s*[)）\\]】]\\s*$",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern PIECE =
            Pattern.compile("^(.{1,32}?)\\s*[（(\\[【]\\s*([\\p{IsHan}]{1,2})\\s*[)）\\]】]$");

    private static final Pattern CODE =
            Pattern.compile(
                    "([A-Za-z0-9_]{1,24})\\s*(?:[-=:：~～]|->|→|\\.|、(?=\\p{IsHan}))\\s*"
                            + "([\\p{IsHan}A-Za-z][\\p{IsHan}A-Za-z/（）()]{0,19})");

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
                && !repeated.group(2).matches(".*(?:比|率|分|指|系|序|倍|参|因|均|基|版|位|号|得|常|名|权).*")) {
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

package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 规则与模型路径共用比较词和边界含义。缺失、冲突或未知的操作符都不能隐式改成大于或等于。 */
final class NumericComparison {
    private static final Vocabulary CONDITIONS = Vocabulary.of("conditions");
    private static final Vocabulary WORDS = Vocabulary.of("comparison");
    private static final String PREFIX =
            "(?:%s|%s|%s|%s)"
                    .formatted(
                            CONDITIONS.rxGroup("compare"),
                            CONDITIONS.rx("equal"),
                            WORDS.rxGroup("operator"),
                            WORDS.rx("relation"));
    private static final String SUFFIX = WORDS.rxGroup("tail");
    private static final String NUMBER = "-?[0-9]+(?:\\.[0-9]+)?";
    private static final Pattern MODIFIERS = Pattern.compile(WORDS.rx("modifier") + "{0,3}");

    private NumericComparison() {}

    static boolean qualifier(String text) {
        return MODIFIERS.matcher(text).matches();
    }

    static Pattern expression(boolean optionalPrefix) {
        return Pattern.compile(
                "(%s)%s了?\\s*(%s)(%s)?(%s)?(%s)?"
                        .formatted(
                                PREFIX,
                                optionalPrefix ? "?" : "",
                                NUMBER,
                                MetricQuantity.magnitude(),
                                MetricQuantity.unitPattern(),
                                SUFFIX),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static @Nullable String resolve(@Nullable String prefix, @Nullable String suffix) {
        String after = suffix == null ? "" : WORDS.meaning("tail", suffix);
        if (suffix != null && after.isEmpty()) {
            return null;
        }
        if (prefix == null || WORDS.is("relation", prefix)) {
            return after.isEmpty() ? null : after;
        }
        String code = CONDITIONS.is("equal", prefix) ? "eq" : CONDITIONS.meaning("compare", prefix);
        if (code.isEmpty()) {
            code = WORDS.meaning("operator", prefix);
        }
        if (code.isEmpty()) {
            code = WORDS.meaning("bound", prefix);
        }
        if (!after.isEmpty() && !after.equals(code)) {
            return null;
        }
        return switch (code) {
            case "gt", "gte", "lt", "lte", "eq" -> code;
            default -> null;
        };
    }

    static String required(String token) {
        var code = resolve(token, null);
        if (code == null) {
            throw new IllegalArgumentException("不能确定比较方向");
        }
        return code;
    }
}

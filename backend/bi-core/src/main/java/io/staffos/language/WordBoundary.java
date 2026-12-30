package io.staffos.language;

import java.util.Set;
import java.util.stream.Collectors;

/** 词法扫描和目录匹配共用边界。文字类型由语言包声明并经 JDK 校验。 */
final class WordBoundary {
    private static final Set<Character.UnicodeScript> COMPACT =
            Vocabulary.of("gloss").terms("script.compact").stream()
                    .map(Character.UnicodeScript::forName)
                    .collect(Collectors.toUnmodifiableSet());
    private static final String ADJACENT =
            COMPACT.stream()
                    .map(s -> "\\p{Is" + s.name() + "}")
                    .sorted()
                    .collect(Collectors.joining("", "[", "]"));
    private static final String LETTER = "[\\p{L}\\p{M}\\p{N}_&&[^" + ADJACENT + "]]";

    private WordBoundary() {}

    static String expression(String body) {
        return "(?:(?<!" + LETTER + ")|(?=" + ADJACENT + "))(?:" + body + ")(?:(?!" + LETTER
                + ")|(?<=" + ADJACENT + "))";
    }

    static boolean inside(String text, int at) {
        return at > 0
                && at < text.length()
                && part(text.codePointBefore(at))
                && part(text.codePointAt(at));
    }

    private static boolean part(int cp) {
        if (cp < 128) {
            return cp == '_' || Character.isLetterOrDigit(cp);
        }
        return !COMPACT.contains(Character.UnicodeScript.of(cp))
                && (Character.isLetterOrDigit(cp)
                        || Character.getType(cp) == Character.NON_SPACING_MARK
                        || Character.getType(cp) == Character.COMBINING_SPACING_MARK);
    }
}

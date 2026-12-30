package io.staffos.modeling;

import io.staffos.datasource.jdbc.FallbackValueDetector;
import io.staffos.language.Vocabulary;
import java.lang.Character.UnicodeScript;
import java.text.Normalizer;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 标签形状和保留词检查。脚本由词表指定；不接受未知脚本或把不同字母表混拼成一个词。 */
final class AliasPolicy {
    private static final Vocabulary WORDS = Vocabulary.of("gloss");
    private static final Set<UnicodeScript> COMPACT = scripts("script.compact");
    private static final Set<UnicodeScript> SPACED = scripts("script.spaced");
    private static final Pattern PHRASE =
            Pattern.compile("(?:\\p{L}['’])?\\p{L}{2,25}(?:[ -](?:\\p{L}['’])?\\p{L}{2,20}){0,4}");
    private static final Pattern RESERVED = Pattern.compile("(?iu)" + WORDS.rxGroup("reserved"));
    private static final Pattern RESERVED_WORD =
            Pattern.compile("(?iu)(?<!\\p{L})" + WORDS.rxGroup("reserved") + "(?!\\p{L})");

    private AliasPolicy() {}

    private static Set<UnicodeScript> scripts(String key) {
        return WORDS.terms(key).stream()
                .map(UnicodeScript::forName)
                .collect(Collectors.toUnmodifiableSet());
    }

    static boolean compact(String text) {
        return !text.isBlank()
                && text.codePoints()
                        .allMatch(ch ->
                                Character.isLetter(ch) && COMPACT.contains(UnicodeScript.of(ch)));
    }

    static boolean label(String text) {
        if (text.length() < 2 || text.length() > 48) {
            return false;
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFC);
        if (compact(normalized)) {
            int count = normalized.codePointCount(0, normalized.length());
            return count >= 2 && count <= 24;
        }
        if (!PHRASE.matcher(normalized).matches()) {
            return false;
        }
        var script = UnicodeScript.of(normalized.codePointAt(0));
        return SPACED.contains(script)
                && normalized
                        .codePoints()
                        .filter(Character::isLetter)
                        .allMatch(ch -> UnicodeScript.of(ch) == script);
    }

    static boolean safe(String alias) {
        if (!label(alias)) {
            return false;
        }
        String normalized = Vocabulary.normalize(alias);
        if (WORDS.is("generic", normalized) || UnitEvidence.of(normalized) != null) {
            return false;
        }
        var protectedWords = compact(normalized) ? RESERVED : RESERVED_WORD;
        return !protectedWords.matcher(normalized.replace('-', ' ')).find()
                && FieldInference.fileSensitivity(normalized) < 2
                && !FallbackValueDetector.isProtectedColumnName(normalized.replace(' ', '_'));
    }

    static boolean translation(String primary, String alternate) {
        // 同形文字的括号往往是口径补充，应显式使用别名声明，不能自行剥离。
        return label(primary) && safe(alternate) && compact(primary) != compact(alternate);
    }
}

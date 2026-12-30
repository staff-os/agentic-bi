package io.staffos.common;

import io.staffos.language.Vocabulary;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 预览、建模与值域画像共用的标识符敏感线索。不会参与降低已发布或手工给出的密级。 */
public final class IdentifierSensitivity {
    private static final Vocabulary TERMS = Vocabulary.of("modeling");
    private static final Pattern SEPARATOR = Pattern.compile("[^\\p{L}]+");
    private static final Pattern CAMEL =
            Pattern.compile("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    private static final List<String> SECRET = compactHints("sensitive.secret");
    private static final List<String> CONTACT = compactHints("sensitive.contact");
    private static final List<String> PERSONAL = compactHints("sensitive.personal");

    private IdentifierSensitivity() {}

    private static List<String> compactHints(String group) {
        return TERMS.terms(group).stream().map(s -> SEPARATOR.matcher(s).replaceAll("")).toList();
    }

    public static int level(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        var normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        String name = normalized.toLowerCase(Locale.ROOT);
        String compact = SEPARATOR.matcher(name).replaceAll("");
        if (SECRET.stream().anyMatch(compact::contains)
                || CONTACT.stream().anyMatch(compact::contains)
                || TERMS.terms("sensitive.private").stream().anyMatch(compact::contains)
                || phone(normalized, compact)) {
            return 3;
        }
        if (PERSONAL.stream().anyMatch(compact::contains)) {
            return 2;
        }
        return TERMS.terms("sensitive.internal").stream().anyMatch(name::contains) ? 1 : 0;
    }

    /** 独立缩写识别词界、驼峰、数字和连接符。嵌在完整词内时须有角色或号码语义佐证。 */
    private static boolean phone(String raw, String compact) {
        for (String token : TERMS.terms("phone.abbreviation")) {
            if (!compact.contains(token)) {
                continue;
            }
            String spaced = CAMEL.matcher(raw).replaceAll(" ").toLowerCase(Locale.ROOT);
            for (var word : SEPARATOR.split(spaced)) {
                if (word.equals(token)
                        || TERMS.terms("phone.marker").stream()
                                .anyMatch(marker -> word.contains(token + marker))) {
                    return true;
                }
            }
            if (compact.equals(token)
                    || compact.indexOf(token) != compact.lastIndexOf(token)
                    || TERMS.terms("phone.owner").stream()
                            .anyMatch(owner ->
                                    compact.contains(owner + token)
                                            || compact.contains(token + owner))) {
                return true;
            }
        }
        return false;
    }
}

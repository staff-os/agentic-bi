package io.staffos.modeling;

import io.staffos.language.Vocabulary;
import java.util.List;
import java.util.regex.Pattern;

/** 列名与表名保留词界，缩写和语义角色只能命中完整词素。 */
record IdentifierWords(List<String> tokens) {
    private static final Pattern CAMEL =
            Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    private static final Pattern DELIMITER = Pattern.compile("[^\\p{L}\\p{N}]+");

    static IdentifierWords of(String raw) {
        var text = Vocabulary.normalize(CAMEL.matcher(raw).replaceAll("_"));
        return new IdentifierWords(
                DELIMITER.splitAsStream(text).filter(word -> !word.isBlank()).toList());
    }

    String key() {
        return String.join("_", tokens);
    }

    String last() {
        return tokens.isEmpty() ? "" : tokens.getLast();
    }

    boolean any(Vocabulary vocabulary, String group) {
        return tokens.stream().anyMatch(word -> vocabulary.is(group, word));
    }

    boolean prefix(Vocabulary vocabulary, String group) {
        return tokens.size() > 1 && vocabulary.is(group, tokens.getFirst());
    }
}

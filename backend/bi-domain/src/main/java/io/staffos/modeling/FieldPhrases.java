package io.staffos.modeling;

import io.staffos.datasource.jdbc.FallbackValueDetector;
import io.staffos.language.Vocabulary;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 字段形态只提供候选名，不修改指标的计算方式、单位或来源权限。 */
final class FieldPhrases {
    private static final Vocabulary WORDS = Vocabulary.of("gloss");

    private static final Pattern COMPOUND = Pattern.compile("(?:\\p{L}+_){1,4}\\p{L}+");
    private static final List<Vocabulary> FORMS =
            Vocabulary.languages().stream()
                    .map(lang -> Vocabulary.of("gloss", lang))
                    .filter(v ->
                            v.has("amount.full") && v.has("amount.short") && v.has("amount.stem"))
                    .toList();

    private FieldPhrases() {}

    static List<String> suggest(String column, String title, boolean measure) {
        Set<String> names = new LinkedHashSet<>();
        String key = IdentifierWords.of(column).key();
        if (!measure
                && AliasPolicy.compact(title)
                && title.length() >= 2
                && title.length() <= 18
                && naturalWord(key)) {
            names.add(key);
        }
        if (COMPOUND.matcher(key).matches() && !FallbackValueDetector.isProtectedColumnName(key)) {
            compound(key, measure, names);
        }
        if (measure && AliasPolicy.compact(title)) {
            FORMS.forEach(v -> amount(title, v, names));
        }
        return names.stream()
                .filter(AliasPolicy::safe)
                .filter(w -> !w.equalsIgnoreCase(title))
                .toList();
    }

    /** 短码不能仅凭形似单词而成为公开别名。此处只处理使用已配置发音线索的标识符。 */
    private static boolean naturalWord(String key) {
        if (!key.matches("[a-z]{4,24}")
                || WORDS.terms("unsafe.identifier").stream().anyMatch(key::contains)) {
            return false;
        }
        int consonants = 0;
        boolean vowel = false;
        for (String ch : key.split("")) {
            boolean sound = WORDS.is("vowel", ch);
            vowel |= sound;
            consonants = sound || WORDS.is("glide", ch) ? 0 : consonants + 1;
            if (consonants > 4) {
                return false;
            }
        }
        return vowel;
    }

    private static void compound(String key, boolean measure, Set<String> names) {
        var parts = key.split("_");
        int last = parts.length - 1;
        String suffix = WORDS.meaning("expand", parts[last]);
        if (!suffix.isEmpty()) {
            parts[last] = suffix;
        }
        for (String word : parts) {
            if (WORDS.is("technical", word)) {
                return;
            }
        }
        String phrase = String.join(" ", parts);
        if (!AliasPolicy.safe(phrase)) {
            return;
        }
        names.add(phrase);
        if (!measure && WORDS.is("attribute", parts[last])) {
            names.add(phrase.substring(0, phrase.lastIndexOf(' ')));
        }
    }

    /** 长短尾缀必须来自同一语言；短尾缀只有在业务词根明确时才能展开。 */
    private static void amount(String name, Vocabulary forms, Set<String> names) {
        String full = forms.terms("amount.full").getFirst();
        String abbreviated = forms.terms("amount.short").getFirst();
        if (name.endsWith(full)) {
            String stem = name.substring(0, name.length() - full.length());
            if (stem.length() >= 2 && stem.length() <= 16) {
                names.add(stem + abbreviated);
            }
        } else if (name.endsWith(abbreviated)) {
            String stem = name.substring(0, name.length() - abbreviated.length());
            if (forms.terms("amount.stem").stream()
                    .anyMatch(w ->
                            stem.endsWith(w)
                                    && stem.length() - w.length() >= 2
                                    && stem.length() - w.length() <= 16)) {
                names.add(stem + full);
            }
        }
    }
}

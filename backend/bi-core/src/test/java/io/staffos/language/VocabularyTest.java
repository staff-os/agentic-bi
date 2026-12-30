package io.staffos.language;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VocabularyTest {
    private static final Vocabulary EXAMPLE = Vocabulary.of("example");

    @Test
    void literalPatternsAreQuotedNonCapturingAndLongestFirst() {
        var pattern = EXAMPLE.pattern("literal");
        for (var s : List.of("a+b", "(foo|bar)", "x\\Ey")) {
            assertThat(pattern.matcher(s).matches()).as(s).isTrue();
        }
        assertThat(pattern.matcher("aaaaab").matches()).isFalse();
        var m = pattern.matcher("a b");
        assertThat(m.find()).isTrue();
        assertThat(m.group()).isEqualTo("a b");
        assertThat(m.groupCount()).isZero();
    }

    @Test
    void unicodeBoundariesKeepWordsAndMixedLabels() {
        var p = Pattern.compile(Vocabulary.boundary("par|先月|昨日|按"));
        assertThat(p.matcher("épargne").find()).isFalse();
        assertThat(p.matcher("paris").find()).isFalse();
        assertThat(p.matcher("a_par").find()).isFalse();
        for (var s : List.of("先月のarea別GMV", "按GMV", "@0昨日", "按1", "par école", "上周par渠道")) {
            assertThat(p.matcher(s).find()).as(s).isTrue();
        }
        assertThat(Vocabulary.inside("收入équipe", 2)).isFalse();
        assertThat(Vocabulary.inside("équipe", 1)).isTrue();
    }

    @Test
    void indexesAreStableScopedAndNeverDecidedByOrder() {
        assertThat(EXAMPLE.meaning("label", " Re\u0301sume\u0301 ")).isEqualTo("short");
        assertThat(EXAMPLE.meaning("label", "未知")).isEmpty();
        assertThatThrownBy(() -> EXAMPLE.meaning("ambiguous", "top"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(EXAMPLE.except("en").terms("label.short")).containsExactly("摘要");
        assertThat(Vocabulary.of("example", "en").terms("label.short")).containsExactly("Résumé");
        assertThat(Vocabulary.of("example", "es").keys("")).isEmpty();
        assertThatThrownBy(() -> EXAMPLE.terms("literal").add("a"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> EXAMPLE.rx("typo")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Vocabulary.of("../example"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(
                        IntStream.range(0, 100)
                                .parallel()
                                .mapToObj(i -> Vocabulary.of("example").pattern("literal"))
                                .distinct())
                .hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "[]",
                "null",
                "{\"x\":[]}",
                "{\"x\":[3]}",
                "{\"x\":[\" \"]}",
                "{\"x\":[\"bad\\nvalue\"]}",
                "{\"x\":[\"foo\"],\"x\":[\"bar\"]}",
                "{\"x\":[\"a\"]} {}",
                "{\".key\":[\"a\"]}"
            })
    void malformedPacksCannotPartiallyLoad(String input) {
        assertThatThrownBy(() -> LanguageResources.parse(input))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void templateSubstitutionOnlyAcceptsNamedLiteralGroups() {
        var compiled = Pattern.compile(EXAMPLE.expand("^({{literal}})$"));
        assertThat(compiled.matcher("a+b").matches()).isTrue();
        assertThat(compiled.matcher("aaaaab").matches()).isFalse();
        assertThat(compiled.matcher("").groupCount()).isOne();
        assertThatThrownBy(() -> EXAMPLE.expand("{{undefined.group}}"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void packagedDictionariesAreReadable() {
        for (var module :
                List.of(
                        "catalog",
                        "gloss",
                        "objects",
                        "query",
                        "time",
                        "conditions",
                        "rates",
                        "measures",
                        "modeling")) {
            var dictionary = Vocabulary.of(module);
            for (String key : dictionary.keys("")) {
                var p = Pattern.compile(dictionary.rx(key));
                for (String term : dictionary.terms(key)) {
                    assertThat(p.matcher(term).matches())
                            .as("%s %s %s", module, key, term)
                            .isTrue();
                }
            }
        }
    }
}

package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class TermVectorsTest {
    private static CatalogGraph.Document doc(String key, String name, String alias) {
        return new CatalogGraph.Document(key, name, List.of(alias), "", "");
    }

    @Test
    void counterRequiresAnUnambiguousPublishedLabelAndNeverCrossesCatalogs() {
        var a = doc("a", "装配批次", "批数");
        var b = doc("b", "保养周期", "年数");
        var unique = new TermVectors(List.of(a, b));
        var request = unique.encode("上周处理了几批");
        assertThat(TermVectors.score(request, unique.document(a)))
                .isGreaterThan(TermVectors.score(request, unique.document(b)));
        assertThat(request).containsExactly(unique.encode("处理了几批"));
        var other = doc("c", "验收批次", "批量");
        var ambiguous = new TermVectors(List.of(a, other));
        var unrelated = new TermVectors(List.of(b));
        assertThat(ambiguous.encode("处理了几批")).isNotEqualTo(request);
        assertThat(unrelated.encode("处理了几批")).isNotEqualTo(request);
        assertThat(unique.encode("处理了几批")).containsExactly(request);
    }
}

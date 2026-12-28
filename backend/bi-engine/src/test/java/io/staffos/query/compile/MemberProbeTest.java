package io.staffos.query.compile;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.SemanticType;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MemberProbeTest {
    private static DatasetField column(String type) {
        return new DatasetField(
                "code",
                "main.code",
                type,
                SemanticType.DIMENSION,
                0,
                "code",
                "代码",
                List.of("main"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "INTEGER",
                "SMALLINT",
                "BIGINT",
                "int4",
                "decimal(12, 3)",
                "NUMBER",
                "DOUBLE PRECISION"
            })
    void numericLookupCannotTurnWordsIntoZerosOrReadTheWholeColumn(String type) {
        for (var dialect : Dialect.values()) {
            var empty =
                    Predicates.probe(column(type), List.of("过期", "无记录", "数字12", "1/2"), dialect);
            assertThat(empty.text()).isEqualTo("1 = 0");
            assertThat(empty.params()).isEmpty();
            var probe = Predicates.probe(column(type), List.of("甲", "-2", "0", "27", "乙"), dialect);
            assertThat(probe.text()).doesNotContain("27", "甲", "乙");
            assertThat(probe.params())
                    .containsExactly(
                            BigDecimal.valueOf(-2), BigDecimal.ZERO, BigDecimal.valueOf(27));
        }
    }

    @Test
    void textualCodesKeepAllLeadingZeros() {
        var terms = List.of("01", "1", "001", "分区甲");
        var result = Predicates.probe(column("varchar"), terms, Dialect.H2);
        assertThat(result.params()).containsExactlyElementsOf(terms);
    }
}

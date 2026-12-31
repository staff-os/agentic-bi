package io.staffos.query.compile;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.SemanticType;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 建模保存的过滤值都是文本，按字段类型转换后才能绑定到布尔列和数值列。 */
class TypedFilterTest {
    static DatasetField field(String name, String type) {
        return new DatasetField(
                name,
                "t." + name,
                type,
                SemanticType.IDENTIFIER,
                0,
                null,
                "",
                List.of("t"),
                List.of());
    }

    @ParameterizedTest
    @ValueSource(strings = {"boolean", "BOOL", "Boolean"})
    void booleanColumnsReceiveBooleans(String type) {
        assertThat(Predicates.typed(List.of("false", "TRUE", true), field("gone", type)))
                .containsExactly(false, true, true);
        // 不是布尔字面量的内容保持原样，由数据库报错，不猜测含义
        assertThat(Predicates.typed(List.of("yes", "0"), field("gone", type)))
                .containsExactly("yes", "0");
    }

    @Test
    void otherColumnsKeepTheirText() {
        assertThat(Predicates.typed(List.of("false"), field("status", "varchar")))
                .containsExactly("false");
        assertThat(Predicates.typed(List.of("7", "false"), field("code", "int")))
                .containsExactly(new BigDecimal("7"), "false");
    }
}

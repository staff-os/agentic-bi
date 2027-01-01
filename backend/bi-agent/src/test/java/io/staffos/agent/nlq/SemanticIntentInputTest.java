package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class SemanticIntentInputTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static SemanticIntent parse(String conditions) {
        return SemanticIntent.parse(
                        JSON.readTree(
                                """
                                {"status":"EXECUTABLE","intent":{"metrics":["amount"],%s}}
                                """
                                        .formatted(conditions)))
                .orElseThrow();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "\"row_filters\":[null]",
                "\"row_filters\":false",
                "\"row_filters\":[{\"field\":\"city\",\"op\":\"in\",\"value\":[\"a\",null]}]",
                "\"row_filters\":[{\"field\":\"city\",\"op\":\"in\",\"value\":[[\"a\"]]}]",
                "\"filters\":{\"field\":\"city\",\"op\":\"eq\",\"value\":null}",
                "\"dimensions\":[\"city\",{}]",
                "\"time\":{\"compare\":[\"mom\",\"yoy\"]}",
                "\"having\":[false]",
                "\"limit\":1.5",
                "\"order_by\":[{\"field\":\"amount\",\"direction\":\"asc\",\"desc\":true}]",
                "\"derived\":[{\"name\":\"share\"}]"
            })
    void rejectsIncompleteRequirements(String conditions) {
        assertThatThrownBy(() -> parse(conditions)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void explicitNullCheckNeedsNoValue() {
        var intent = parse("\"row_filters\":[{\"field\":\"city\",\"op\":\"is_null\"}]");
        var query = intent.query();
        assertThat(query).isNotNull();
        assertThat(query.rowFilters()).hasSize(1);
        assertThat(query.rowFilters().getFirst().op()).isEqualTo("is_null");
    }
}

package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.query.demo.DemoModel;
import java.time.LocalDate;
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

    @ParameterizedTest
    @ValueSource(strings = {"is_null", "is_not_null"})
    void explicitNullCheckNeedsNoValue(String op) {
        String filter = "\"row_filters\":[{\"field\":\"city\",\"op\":\"" + op + "\"";
        var intent = parse(filter + "}]");
        var query = intent.query();
        assertThat(query).isNotNull();
        assertThat(query.rowFilters()).hasSize(1);
        assertThat(query.rowFilters().getFirst().op()).isEqualTo(op);
        assertThat(query.rowFilters().getFirst().value()).isNull();
        assertThatThrownBy(() -> parse(filter + ",\"value\":1}]"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void periodRequiresAnIndependentMatch() {
        String question = "sales last month";
        assertThat(verify(question, "last_month").relative()).isEqualTo("last_month");
        assertThatThrownBy(() -> verify(question, "this_year"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify("sales last month or this month", "this_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    private static IntentTimeVerifier.ResolvedTimeIntent verify(String question, String range) {
        var spec = parse("\"time\":{\"range\":\"" + range + "\"}").query();
        assertThat(spec).isNotNull();
        return IntentTimeVerifier.verify(
                question,
                spec.time(),
                Turn.NEW,
                false,
                DemoModel.steward("sam"),
                () -> LocalDate.of(2026, 12, 15));
    }
}

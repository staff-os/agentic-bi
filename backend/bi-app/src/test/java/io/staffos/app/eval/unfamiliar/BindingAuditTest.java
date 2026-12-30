package io.staffos.app.eval.unfamiliar;

import static io.staffos.app.eval.unfamiliar.BindingAudit.sameRows;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BindingAuditTest {
    @Test
    void keepsMissingEmptyAndZeroDistinct() {
        var keys = List.of("n");
        var empty = Collections.<Object>singletonList(null);
        assertThat(sameRows(List.of(empty), keys, List.of(Collections.singletonMap("n", null))))
                .isTrue();
        assertThat(sameRows(List.of(empty), keys, List.of(Map.of("n", 0)))).isFalse();
        assertThat(sameRows(List.of(empty), keys, List.of(Map.of()))).isFalse();
        assertThat(sameRows(List.of(), keys, List.of(Map.of("n", 0)))).isFalse();
    }

    @Test
    void detectsFanoutWrongSourceAndSwappedMeasures() {
        List<List<Object>> gold = List.of(List.of(10, 20), List.of(9, 11));
        var keys = List.of("units", "amount");
        Map<String, Object> a = Map.of("units", 10.0, "amount", 20);
        Map<String, Object> b = Map.of("units", 9, "amount", 11);
        assertThat(sameRows(gold, keys, List.of(b, a))).isTrue();
        assertThat(sameRows(gold, keys, List.of(a, a))).isFalse();
        assertThat(sameRows(gold, keys, List.of(a, b, b))).isFalse();
        assertThat(sameRows(gold, keys.reversed(), List.of(b, a))).isFalse();
        assertThat(BindingAudit.sameSources(List.of("stock"), List.of("sales"))).isFalse();
    }
}

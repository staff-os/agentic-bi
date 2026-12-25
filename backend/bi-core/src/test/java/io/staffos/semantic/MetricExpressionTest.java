package io.staffos.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.semantic.model.MetricExpression;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MetricExpressionTest {
    private static double value(String expression) {
        return MetricExpression.evaluate(expression, Map.of("a", 12d, "b", 4d, "c", 0d));
    }

    @Test
    void evaluatesWithTheUsualPrecedence() {
        assertThat(value("a / b")).isEqualTo(3);
        assertThat(value("a - b - 2")).isEqualTo(6);
        assertThat(value("a / b / 3")).isEqualTo(1);
        assertThat(value("(a + b) * 0.5 - -b")).isEqualTo(12);
        assertThat(value("a / c")).isInfinite();
        assertThat(value("c / c")).isNaN();
    }

    @Test
    void rejectsMissingValuesAndBrokenExpressions() {
        assertThatThrownBy(() -> value("a / d")).hasMessageContaining("缺少指标 d");
        assertThatThrownBy(() -> value("a / ")).hasMessageContaining("不完整");
        assertThatThrownBy(() -> value("(a + b")).hasMessageContaining("括号不配对");
        assertThatThrownBy(() -> value("a b")).hasMessageContaining("无法理解");
    }
}

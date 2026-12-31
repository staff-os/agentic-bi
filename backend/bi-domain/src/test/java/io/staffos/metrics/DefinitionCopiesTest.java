package io.staffos.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.semantic.model.ConversionSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.NonAdditiveSpec;
import io.staffos.semantic.model.NonAdditiveSpec.WindowChoice;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 定义换日期、换过滤条件，以及与口径互相转换时，窗口和转化定义都要保留。 */
class DefinitionCopiesTest {
    private static final LocalDate DAY = LocalDate.of(2026, 1, 2);
    private static final Definition SAMPLE =
            new Definition(
                    null,
                    null,
                    null,
                    List.of(new FieldFilter("channel", "eq", List.of("搜索"))),
                    "dt",
                    Additivity.NON_ADDITIVE,
                    null,
                    DAY,
                    new NonAdditiveSpec("dt", WindowChoice.MAX, List.of("channel")),
                    new ConversionSpec(
                            "visits",
                            "orders",
                            ConversionSpec.MatchMode.DIMENSION,
                            "user",
                            null,
                            ConversionSpec.CalcMode.RATE,
                            ConversionSpec.WindowType.WINDOW,
                            7,
                            "day"));

    @Test
    void copiesKeepWindowAndConversion() {
        assertThat(SAMPLE.from(DAY.plusDays(1)).from(DAY)).isEqualTo(SAMPLE);
        var filtered = SAMPLE.withFilters(List.of());
        assertThat(filtered.filters()).isEmpty();
        assertThat(filtered.effectiveFrom()).isNull();
        assertThat(filtered.withFilters(SAMPLE.filters()).from(DAY)).isEqualTo(SAMPLE);
        assertThat(
                        Definition.of(
                                SAMPLE.toCaliber(
                                        "rate", 2, "ds", "调整", CaliberStatus.REVIEW, null)))
                .isEqualTo(SAMPLE);
    }
}

package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Metric;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ThresholdProofTest {
    @Test
    void takeDoesNotReverseAnExplicitAscendingOrder() {
        var first = Ranking.of("按容量从小到大排序，只取前3");
        assertThat(first.ascending()).isTrue();
        assertThat(first.top()).isEqualTo(3);
        assertThat(Ranking.of("按容量从大到小排序，只取前3").ascending()).isFalse();
    }

    @Test
    void explicitlyRequestedGroupsTakePriority() {
        var model = io.staffos.query.demo.DemoModel.load(java.time.LocalDate.of(2025, 6, 15));
        assertThat(GroupingTerms.onlyFilter("限定渠道是直播、搜索，按省份看成交额", "channel", model)).isTrue();
        assertThat(GroupingTerms.onlyFilter("限定渠道是直播、搜索，按省份和渠道分组", "channel", model)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "80,千克,克,80000",
        "3,吨,公斤,3000",
        "2500,米,km,2.5",
        "10000,元,万元,1",
        "50,百万元,万元,5000",
        "3,小时,分钟,180",
        "1.2,公斤,kg,1.2",
        "3,件,件,3"
    })
    void exactOnly(String raw, String from, String to, String expected) {
        assertThat(MetricQuantity.convert(new BigDecimal(raw), from, to))
                .isEqualByComparingTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"1,分钟,小时", "8,美元,元", "75,千克,千米", "1,箱,件", "100,米,平方", "2,吨,元"})
    void noSilentGuess(String raw, String from, String to) {
        assertThat(MetricQuantity.convert(new BigDecimal(raw), from, to)).isNull();
    }

    private static TableVocabulary.Column column(String name, String unit) {
        var metric =
                new Metric(
                        "k",
                        name,
                        List.of(),
                        "",
                        "demo",
                        MetricType.ATOMIC,
                        unit,
                        "number",
                        Polarity.NEUTRAL,
                        "main",
                        "owner",
                        List.of(),
                        null);
        return new TableVocabulary.Column(
                "v", name, "", Map.of(AggFunction.SUM, metric), List.of());
    }

    @Test
    void wordsInTheTitleDoNotDefineScale() {
        assertThat(MetricQuantity.threshold("5", null, "千克", column("百万级设备净重（公斤）", "公斤")))
                .isEqualByComparingTo("5");
        assertThat(MetricQuantity.threshold("5", null, "元", column("成本（美元）", "元"))).isNull();
        assertThat(MetricQuantity.threshold("5", "万", "元", column("总额", ""))).isNull();
        assertThat(MetricQuantity.threshold("5", null, "平方米", column("占地面积", ""))).isNull();
        assertThat(MetricQuantity.threshold("5", null, "元", column("总额（千元）", "")))
                .isEqualByComparingTo("0.005");
        assertThat(MetricQuantity.threshold("5", null, "公斤", column("产出（千克）", "")))
                .isEqualByComparingTo("5");
    }

    @Test
    void operatorsRequireEvidence() {
        assertThat(NumericComparison.resolve("达到", null)).isEqualTo("gte");
        assertThat(NumericComparison.resolve("低于", "以上")).isNull();
        assertThat(NumericComparison.resolve("超过", "以下")).isNull();
        assertThat(NumericComparison.resolve("有意", null)).isNull();
        assertThat(NumericComparison.resolve("在", "以下")).isEqualTo("lte");
        assertThatThrownBy(() -> NumericComparison.required("接近"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"千克", "千米", "千瓦时"})
    void physicalUnitIsNeverANumericPrefix(String unit) {
        var m = TableIntent.COMPARISON.matcher("大于2" + unit);
        assertThat(m.matches()).isTrue();
        assertThat(m.group(3)).isNull();
        assertThat(m.group(4)).isEqualTo(unit);
    }
}

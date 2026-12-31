package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** 按单位推断的分子和分母都必须是期间合计，且只看提问人能查的指标。 */
class UnitOperandTest {
    private static final String QUESTION = "本月平均每吨货的运输费";
    private static final Scope WHO = new Scope("t1", "w", "alice", Set.of(), Map.of(), 1);

    private record Item(
            String key,
            String name,
            String unit,
            AggFunction fn,
            Additivity additivity,
            int sensitivity,
            boolean offline) {}

    private static final Item FEE =
            new Item("fee", "运输费", "元", AggFunction.SUM, Additivity.ADDITIVE, 0, false);

    private static Item weight(Additivity additivity) {
        return new Item("weight", "货物重量", "吨", AggFunction.SUM, additivity, 0, false);
    }

    private static Item price(int sensitivity, boolean offline) {
        return new Item(
                "price",
                "合同运价",
                "元/吨",
                AggFunction.AVG,
                Additivity.NON_ADDITIVE,
                sensitivity,
                offline);
    }

    private static @Nullable UnitDivision find(Item... items) {
        var out = DemoModel.load(LocalDate.of(2026, 12, 15)).toBuilder();
        List<DatasetField> fields = new ArrayList<>();
        for (Item i : items) {
            fields.add(
                    new DatasetField(
                            i.key(),
                            "t." + i.key(),
                            "decimal",
                            SemanticType.MEASURE,
                            i.sensitivity(),
                            null,
                            i.name(),
                            List.of(),
                            List.of()));
            out.putMetric(
                    new Metric(
                            i.key(),
                            i.name(),
                            List.of(),
                            "",
                            "trade",
                            MetricType.ATOMIC,
                            i.unit(),
                            "number",
                            Polarity.NEUTRAL,
                            i.key() + "@v1",
                            "ada",
                            List.of(),
                            i.offline() ? true : null));
            out.putCaliber(
                    new MetricCaliber(
                            i.key() + "@v1",
                            i.key(),
                            1,
                            "haul",
                            new Aggregation(i.fn(), i.key()),
                            null,
                            null,
                            List.of(),
                            "",
                            i.additivity(),
                            "",
                            null,
                            null,
                            CaliberStatus.ACTIVE,
                            "ada",
                            null,
                            null,
                            null,
                            null));
        }
        out.putDataset(
                new Dataset(
                        "haul",
                        "运输单",
                        "trade",
                        DatasetType.SINGLE_TABLE,
                        "一行一条",
                        "warehouse",
                        "haul",
                        "t",
                        List.of(),
                        "",
                        "",
                        fields,
                        null,
                        null,
                        List.of()));
        SemanticModel model = out.build();
        var fee = new Hit(Kind.METRIC, "fee", "运输费", "", "name", "运输费", true, 3);
        String plain = QUESTION.replace("运输费", "   ");
        return UnitDivision.find(QUESTION, plain, List.of(fee), model, WHO);
    }

    @Test
    void twoPeriodTotalsAreDivided() {
        var found = find(FEE, weight(Additivity.ADDITIVE));
        assertThat(found).isNotNull();
        assertThat(found.ratio().metrics()).containsExactly("fee", "weight");
    }

    /** 库存重量取期末值，除出来的不是每吨运费。 */
    @Test
    void aClosingBalanceIsNotADivisor() {
        assertThat(find(FEE, weight(Additivity.SEMI_ADDITIVE))).isNull();
    }

    @Test
    void anAvailablePriceIsAskedAbout() {
        assertThat(find(FEE, weight(Additivity.ADDITIVE), price(0, false))).isNull();
    }

    /** 已下线或密级高于提问人的单价既不能用，也不该让人追问。 */
    @Test
    void unavailablePricesDoNotBlockTheAnswer() {
        assertThat(find(FEE, weight(Additivity.ADDITIVE), price(0, true))).isNotNull();
        assertThat(find(FEE, weight(Additivity.ADDITIVE), price(3, false))).isNotNull();
    }
}

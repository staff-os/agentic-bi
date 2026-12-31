package io.staffos.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.metrics.SemanticDeduplicator.CheckRequest;
import io.staffos.metrics.SemanticDeduplicator.MatchType;
import io.staffos.metrics.SemanticDeduplicator.Suggestion;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SemanticDeduplicatorTest {
    private static final Scope STEWARD =
            new Scope("t1", "sam", "Sam", Set.of("data_steward"), Map.of(), 2);

    @Test
    void detectsExactCaliberSimilarCaliberAndSimilarNameWithinVisibleDomains() {
        SemanticModel model = sampleModel();

        // 1. Exact caliber match despite different name
        var exact =
                SemanticDeduplicator.check(
                        model,
                        STEWARD,
                        new CheckRequest(
                                null,
                                "总成交流水",
                                List.of(),
                                "orders",
                                new Aggregation(AggFunction.SUM, "amount"),
                                null,
                                null,
                                List.of(new FieldFilter("status", "eq", List.of("PAID"))),
                                "dt",
                                null));
        assertThat(exact).hasSize(1);
        assertThat(exact.getFirst().metricKey()).isEqualTo("gmv");
        assertThat(exact.getFirst().matchType()).isEqualTo(MatchType.EXACT_CALIBER);
        assertThat(exact.getFirst().suggestion()).isEqualTo(Suggestion.REUSE_EXISTING);

        // 2. Similar caliber (different filter)
        var similar =
                SemanticDeduplicator.check(
                        model,
                        STEWARD,
                        new CheckRequest(
                                null,
                                "全量订单金额",
                                List.of(),
                                "orders",
                                new Aggregation(AggFunction.SUM, "amount"),
                                null,
                                null,
                                List.of(),
                                "dt",
                                null));
        assertThat(similar).hasSize(1);
        assertThat(similar.getFirst().matchType()).isEqualTo(MatchType.SIMILAR_CALIBER);
        assertThat(similar.getFirst().suggestion()).isEqualTo(Suggestion.NEW_CALIBER_VERSION);

        // 3. Similar name via synonym
        var nameHit =
                SemanticDeduplicator.check(
                        model,
                        STEWARD,
                        new CheckRequest(
                                null,
                                "成交额",
                                List.of(),
                                "other_ds",
                                null,
                                null,
                                null,
                                List.of(),
                                null,
                                null));
        assertThat(nameHit).hasSize(1);
        assertThat(nameHit.getFirst().matchType()).isEqualTo(MatchType.SIMILAR_NAME);

        // 4. Invisible domain metric is never leaked
        Scope restricted = new Scope("t1", "guest", "Guest", Set.of("guest"), Map.of(), 0);
        assertThat(
                        SemanticDeduplicator.check(
                                model,
                                restricted,
                                new CheckRequest(
                                        null,
                                        "GMV",
                                        List.of(),
                                        "orders",
                                        new Aggregation(AggFunction.SUM, "amount"),
                                        null,
                                        null,
                                        List.of(),
                                        "dt",
                                        null)))
                .isEmpty();

        // 5. Omitting timeField resolves dataset default timeField instead of matching other times
        SemanticModel withPayTime =
                model.toBuilder()
                        .putCaliber(
                                new MetricCaliber(
                                        "gmv@v1",
                                        "gmv",
                                        1,
                                        "orders",
                                        new Aggregation(AggFunction.SUM, "amount"),
                                        null,
                                        null,
                                        List.of(new FieldFilter("status", "eq", List.of("PAID"))),
                                        "pay_dt",
                                        Additivity.ADDITIVE,
                                        "按支付时间",
                                        null,
                                        null,
                                        CaliberStatus.ACTIVE,
                                        "sam",
                                        null,
                                        null,
                                        null,
                                        null))
                        .build();
        var omittedTime =
                SemanticDeduplicator.check(
                        withPayTime,
                        STEWARD,
                        new CheckRequest(
                                null,
                                "订单金额",
                                List.of(),
                                "orders",
                                new Aggregation(AggFunction.SUM, "amount"),
                                null,
                                null,
                                List.of(new FieldFilter("status", "eq", List.of("PAID"))),
                                null,
                                null));
        assertThat(omittedTime).hasSize(1);
        assertThat(omittedTime.getFirst().matchType()).isEqualTo(MatchType.SIMILAR_CALIBER);
    }

    private static SemanticModel sampleModel() {
        Dataset ds =
                new Dataset(
                        "orders",
                        "订单",
                        "trade",
                        DatasetType.SINGLE_TABLE,
                        "order",
                        "dw",
                        "fct_orders",
                        "f",
                        List.of(),
                        "dt",
                        "T+1 06:00",
                        List.of(
                                new DatasetField(
                                        "dt", "f.dt", "DATE", SemanticType.TIME, 0, null, "日期"),
                                new DatasetField(
                                        "status",
                                        "f.status",
                                        "VARCHAR",
                                        SemanticType.DIMENSION,
                                        0,
                                        null,
                                        "状态"),
                                new DatasetField(
                                        "amount",
                                        "f.amount",
                                        "DECIMAL",
                                        SemanticType.MEASURE,
                                        0,
                                        null,
                                        "金额")),
                        null,
                        null,
                        List.of());
        return SemanticModel.builder()
                .version(1)
                .dataSources(List.of(new DataSource("dw", "DW", "h2")))
                .domains(
                        List.of(
                                new Domain(
                                        "trade",
                                        "交易",
                                        "交易域",
                                        List.of("admin", "data_steward"),
                                        "sam")))
                .putDataset(ds)
                .putMetric(
                        new Metric(
                                "gmv",
                                "GMV",
                                List.of("成交额", "交易额"),
                                "成交金额",
                                "trade",
                                MetricType.ATOMIC,
                                "元",
                                "currency",
                                Polarity.HIGHER_BETTER,
                                "gmv@v1",
                                "sam",
                                List.of(),
                                null))
                .putCaliber(
                        new MetricCaliber(
                                "gmv@v1",
                                "gmv",
                                1,
                                "orders",
                                new Aggregation(AggFunction.SUM, "amount"),
                                null,
                                null,
                                List.of(new FieldFilter("status", "eq", List.of("PAID"))),
                                "dt",
                                Additivity.ADDITIVE,
                                "默认",
                                null,
                                null,
                                CaliberStatus.ACTIVE,
                                "sam",
                                null,
                                null,
                                null,
                                null))
                .build();
    }
}

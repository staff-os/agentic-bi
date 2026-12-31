package io.staffos.modeling.yaml;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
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
import io.staffos.semantic.model.LogicalView;
import io.staffos.semantic.model.LogicalView.ViewColumn;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SemanticYamlCodecTest {
    private static final Scope STEWARD =
            new Scope("t1", "sam", "Sam", Set.of("data_steward"), Map.of(), 2);
    private static final Scope VIEWER =
            new Scope("t1", "bob", "Bob", Set.of("analyst"), Map.of(), 1);

    @Test
    void exportsAndValidatesRoundTripAndStripsSqlForNonSteward() {
        SemanticModel model = sampleModel();
        String stewardYaml = SemanticYamlCodec.exportYaml(model, STEWARD, null, null);
        assertThat(stewardYaml)
                .contains("semantic-bundle/v1")
                .contains("active_orders_view")
                .contains("SELECT order_id");

        String viewerYaml = SemanticYamlCodec.exportYaml(model, VIEWER, null, null);
        assertThat(viewerYaml).contains("active_orders_view").doesNotContain("SELECT order_id");

        var res = SemanticYamlCodec.validateYaml(stewardYaml, model, STEWARD);
        assertThat(res.valid()).isTrue();
        assertThat(res.topologicalOrder())
                .containsExactly("logicalViews", "datasets", "dimensions", "metrics", "ontology");
        assertThat(res.diffs()).isNotEmpty();
    }

    @Test
    void rejectsInvalidSqlAndDetectsDuplicateMetricInYaml() {
        SemanticModel model = sampleModel();
        String badYaml =
                """
                version: semantic-bundle/v1
                logicalViews:
                  - key: bad_view
                    name: 坏视图
                    domain: trade
                    dataSource: dw
                    sql: "DROP TABLE orders"
                    columns:
                      - name: id
                        dataType: STRING
                        visible: true
                metrics:
                  - key: gmv_dup
                    name: 总成交额
                    domain: trade
                    dataset: orders
                    aggregation:
                      fn: SUM
                      field: amount
                    timeField: dt
                """;
        var res = SemanticYamlCodec.validateYaml(badYaml, model, STEWARD);
        assertThat(res.valid()).isFalse();
        assertThat(res.issues()).anyMatch(i -> i.message().contains("SELECT 或 WITH"));
        assertThat(res.duplicates())
                .anySatisfy(d -> {
                    assertThat(d.metricKey()).isEqualTo("gmv_dup");
                    assertThat(d.matches()).anyMatch(m -> m.metricKey().equals("gmv"));
                });
    }

    private static SemanticModel sampleModel() {
        LogicalView view =
                new LogicalView(
                        "active_orders_view",
                        "有效订单视图",
                        "排除软删除",
                        "trade",
                        "dw",
                        "SELECT order_id, dt, amount FROM fct_orders WHERE status <> 'DELETED'",
                        List.of(
                                new ViewColumn("order_id", "VARCHAR", "订单ID", true),
                                new ViewColumn("dt", "DATE", "日期", true),
                                new ViewColumn("amount", "DECIMAL", "金额", true)),
                        "sam",
                        1);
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
                                        List.of("admin", "data_steward", "analyst"),
                                        "sam")))
                .putLogicalView(view)
                .own(Owned.LOGICAL_VIEW, view.key(), "t1")
                .putDataset(ds)
                .putMetric(
                        new Metric(
                                "gmv",
                                "GMV",
                                List.of("成交额"),
                                "成交额",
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
                                List.of(),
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

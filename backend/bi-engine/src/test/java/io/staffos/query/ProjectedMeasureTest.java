package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.common.BiException;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.NonAdditiveSpec;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

class ProjectedMeasureTest {
    private final QueryFixture fixture =
            new QueryFixture(
                    DatasetPolicies.NONE,
                    model -> {
                        var m = model.metric("order_cnt").orElseThrow();
                        var records =
                                new Metric(
                                        "sample_count",
                                        "样本数",
                                        List.of(),
                                        "",
                                        m.domain(),
                                        MetricType.ATOMIC,
                                        "条",
                                        "number",
                                        m.polarity(),
                                        "sample_count@v1",
                                        m.owner(),
                                        List.of(),
                                        null);
                        var c =
                                new MetricCaliber(
                                        "sample_count@v1",
                                        "sample_count",
                                        1,
                                        "ds_trade",
                                        new Aggregation(AggFunction.COUNT, "dt"),
                                        null,
                                        null,
                                        List.of(),
                                        "dt",
                                        Additivity.ADDITIVE,
                                        "",
                                        null,
                                        null,
                                        CaliberStatus.ACTIVE,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null);
                        return model.toBuilder().putMetric(records).putCaliber(c).build();
                    });
    private final JdbcTemplate raw = new JdbcTemplate(fixture.dataSource);

    /** 临时口径不带窗口，直接派生会把每天的快照相加，必须拒绝。 */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{'operation':'average','field':'order_cnt'}",
                "{'operation':'subset','field':'channel','value':'搜索'}"
            })
    void aSnapshotWindowCannotBeProjected(String projection) {
        String query =
                "{'metrics':[{'metric':'sample_count','projection':"
                        + projection
                        + "}],'time':{'range':'last_week'}}";
        assertThat(fixture.service.execute(Q.of(query), DemoModel.admin("root")).rows()).hasSize(1);
        var windowed =
                new QueryFixture(
                        DatasetPolicies.NONE,
                        model -> {
                            var c = model.caliber("order_cnt@v1").orElseThrow();
                            return model.toBuilder()
                                    .putMetric(
                                            new Metric(
                                                    "sample_count",
                                                    "样本数",
                                                    List.of(),
                                                    "",
                                                    model.metric("order_cnt")
                                                            .orElseThrow()
                                                            .domain(),
                                                    MetricType.ATOMIC,
                                                    "条",
                                                    "number",
                                                    model.metric("order_cnt")
                                                            .orElseThrow()
                                                            .polarity(),
                                                    "sample_count@v1",
                                                    "admin",
                                                    List.of(),
                                                    null))
                                    .putCaliber(
                                            new MetricCaliber(
                                                    "sample_count@v1",
                                                    "sample_count",
                                                    1,
                                                    c.dataset(),
                                                    new Aggregation(AggFunction.COUNT, "dt"),
                                                    null,
                                                    null,
                                                    List.of(),
                                                    "dt",
                                                    Additivity.ADDITIVE,
                                                    "",
                                                    null,
                                                    null,
                                                    CaliberStatus.ACTIVE,
                                                    null,
                                                    null,
                                                    null,
                                                    new NonAdditiveSpec(
                                                            "dt",
                                                            NonAdditiveSpec.WindowChoice.MAX,
                                                            List.of("channel")),
                                                    null))
                                    .build();
                        });
        assertThatThrownBy(() -> windowed.service.execute(Q.of(query), DemoModel.admin("root")))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("无法使用该临时口径");
    }

    @Test
    void averageIgnoresNullButKeepsZero() {
        raw.update(
                "UPDATE fct_trade_di SET order_cnt = CASE WHEN channel='搜索' THEN NULL WHEN"
                        + " channel='推荐' THEN 0 ELSE 8 END");
        var q =
                Q.of(
                        "{'metrics':[{'metric':'sample_count','projection':{'operation':'average','field':'order_cnt'}}],'time':{'range':'last_week'}}");
        var r = fixture.service.execute(q, DemoModel.admin("root"));
        double expected =
                raw.queryForObject(
                        "SELECT AVG(CAST(order_cnt AS DOUBLE)) FROM fct_trade_di WHERE dt BETWEEN"
                                + " '2026-12-07' AND '2026-12-13'",
                        Double.class);
        assertThat(((Number) r.rows().getFirst().get("projected_measure")).doubleValue())
                .isCloseTo(expected, within(0.00001));
        assertThat(r.columns().getFirst().label()).startsWith("平均");
    }

    @Test
    void partPreservesBaseFiltersAndPermissions() {
        var scope = DemoModel.analyst("east", "华东");
        String template =
                "{'metrics':[{'metric':'gmv','projection':{'operation':'subset','field':'channel','value':'%s'}},'gmv'],'derived':[{'name':'fraction','expr':'ratio(projected_measure,"
                    + " gmv)'}],'time':{'range':'last_week'}}";
        for (String channel : List.of("直播", "推荐")) {
            var fraction = fixture.service.execute(Q.of(template.formatted(channel)), scope);
            var full =
                    fixture.service.execute(
                            Q.of("{'metrics':['gmv'],'time':{'range':'last_week'}}"), scope);
            var part =
                    fixture.service.execute(
                            Q.of(
                                    "{'metrics':['gmv'],'filters':{'field':'channel','op':'eq','value':'"
                                            + channel
                                            + "'},'time':{'range':'last_week'}}"),
                            scope);
            double expected =
                    ((Number) part.rows().getFirst().get("gmv")).doubleValue()
                            / ((Number) full.rows().getFirst().get("gmv")).doubleValue();
            assertThat(((Number) fraction.rows().getFirst().get("fraction")).doubleValue())
                    .isCloseTo(expected, within(0.00001));
        }
    }

    @Test
    void allRecordsDoesNotApplyDefaultTimeWindow() {
        var q =
                Q.of(
                        "{'metrics':['sample_count'],'time':{'range':'all_records'},'filters':{'field':'channel','op':'eq','value':'直播'}}");
        var result = fixture.service.execute(q, DemoModel.admin("root"));
        assertThat(result.lineage().resolvedTime()).isNull();
        assertThat(((Number) result.rows().getFirst().get("sample_count")).longValue())
                .isEqualTo(
                        raw.queryForObject(
                                "SELECT COUNT(dt) FROM fct_trade_di WHERE channel='直播'",
                                Long.class));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{'metrics':[{'metric':'sample_count','projection':{'operation':'average','field':'top_buyer_phone'}}]}",
                "{'metrics':[{'metric':'sample_count','projection':{'operation':'average','field':'pay_amount'}}]}",
                "{'metrics':[{'metric':'gmv','projection':{'operation':'average','field':'order_cnt'}}]}",
                "{'metrics':[{'metric':'gmv','projection':{'operation':'subset','field':'category','value':'食品'}}]}",
                "{'metrics':['gmv'],'time':{'range':'all_records'}}",
                "{'metrics':['sample_count'],'time':{'range':'all_records','grain':'day'}}"
            })
    void rejectsUnsupportedOrHiddenInputs(String json) {
        assertThatThrownBy(
                        () -> fixture.service.compile(Q.of(json), DemoModel.analyst("east", "华东")))
                .isInstanceOf(BiException.class);
    }
}

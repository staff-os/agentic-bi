package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.datasource.TablePreview;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.DatasetSpec.TableRef;
import io.staffos.modeling.ModelingService.CreateRequest;
import io.staffos.modeling.ModelingService.JoinSuggestion;
import io.staffos.modeling.SqlDatasets.SqlCheckResult;
import io.staffos.modeling.SqlDatasets.SqlColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.Polarity;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SqlDatasetServiceTest {
    private final ModelingFixture fx = new ModelingFixture();

    @AfterEach
    void close() {
        fx.close();
    }

    @Test
    void checkCreateJoinPublishAndQueryCustomSqlDataset() {
        String sql =
                "SELECT dt, region_code, channel, SUM(page_view) AS pv_sum "
                        + "FROM fct_traffic_di GROUP BY dt, region_code, channel";

        SqlCheckResult checked = fx.service.checkSql(ModelingFixture.TENANT, "warehouse", sql);
        assertThat(checked.columns())
                .extracting(SqlColumn::name)
                .containsExactly("dt", "region_code", "channel", "pv_sum");
        assertThat(checked.rows()).isNotEmpty();

        DatasetRecord created =
                fx.service.create(
                        ModelingFixture.TENANT,
                        "sam",
                        new CreateRequest(
                                "sql_traffic",
                                "自定义流量汇总",
                                "按 SQL 聚合",
                                "trade",
                                "warehouse",
                                "",
                                sql));
        assertThat(created.draft().base().customSql()).isTrue();
        assertThat(created.draft().timeField()).isEqualTo("dt");

        // Summary shows readable SQL label
        assertThat(fx.service.list(ModelingFixture.TENANT))
                .filteredOn(s -> s.key().equals("sql_traffic"))
                .extracting(ModelingService.Summary::baseTable)
                .containsExactly("自定义 SQL");

        // Suggest and add lookup join on top of SQL base
        JoinSuggestion sug =
                fx.service.suggestJoin(
                        ModelingFixture.TENANT, "sql_traffic", created.draft(), "dim_region");
        assertThat(sug.join().keys()).isNotEmpty();

        DatasetSpec withJoinAndMetric =
                new DatasetSpec(
                        created.draft().key(),
                        created.draft().name(),
                        created.draft().description(),
                        created.draft().domain(),
                        created.draft().dataSource(),
                        created.draft().grain(),
                        created.draft().freshnessSla(),
                        created.draft().base(),
                        List.of(sug.join()),
                        created.draft().timeField(),
                        concat(created.draft().fields(), sug.fields()),
                        concat(created.draft().dimensions(), sug.dimensions()),
                        List.of(
                                new MetricSpec(
                                        "sql_pv",
                                        "SQL 浏览量",
                                        List.of(),
                                        "自定义 SQL 汇总浏览量",
                                        new AggSpec(AggFunction.SUM, "pv_sum"),
                                        null,
                                        null,
                                        List.of(),
                                        Additivity.ADDITIVE,
                                        "次",
                                        "number",
                                        Polarity.HIGHER_BETTER,
                                        null)),
                        List.of(),
                        List.of());

        DatasetRecord saved =
                fx.service.save(
                        ModelingFixture.TENANT,
                        "sam",
                        "sql_traffic",
                        withJoinAndMetric,
                        created.version());

        // Preview and distinct values work on SQL datasets
        TablePreview preview =
                fx.service.preview(
                        ModelingFixture.TENANT, "sql_traffic", saved.draft(), ModelingFixture.SAM);
        assertThat(preview.rows()).isNotEmpty();
        assertThat(
                        fx.service
                                .collectValues(
                                        ModelingFixture.TENANT,
                                        "sql_traffic",
                                        saved.draft(),
                                        "channel",
                                        ModelingFixture.SAM)
                                .values())
                .isNotEmpty();

        // Publish and execute a semantic query against the SQL dataset
        ModelingService.Published pub =
                fx.service.publish(ModelingFixture.TENANT, "sam", "sql_traffic", saved.version());
        assertThat(fx.semantics.current().dataset("sql_traffic").orElseThrow().type())
                .isEqualTo(DatasetType.SQL_VIEW);

        QueryResult qr =
                fx.queries.execute(
                        new SemanticQuery(
                                SemanticQuery.VERSION,
                                "sql_traffic",
                                List.of(SemanticQuery.MetricRef.of("sql_pv")),
                                List.of(),
                                List.of(new SemanticQuery.DimensionRef("channel", null, null)),
                                null,
                                null,
                                new TimeSpec(
                                        null,
                                        "day",
                                        TimeSpec.TimeRange.relative("last_n_days", 30),
                                        List.of(),
                                        null,
                                        null),
                                List.of(),
                                100,
                                null),
                        fx.semantics.current(),
                        ModelingFixture.SAM);
        assertThat(qr.rows()).isNotEmpty();

        // Editing SQL to drop a column used by fields/metrics must be rejected on save
        DatasetSpec brokenSql =
                new DatasetSpec(
                        saved.draft().key(),
                        saved.draft().name(),
                        saved.draft().description(),
                        saved.draft().domain(),
                        saved.draft().dataSource(),
                        saved.draft().grain(),
                        saved.draft().freshnessSla(),
                        new TableRef(
                                "",
                                "f",
                                "SELECT dt, region_code FROM fct_traffic_di GROUP BY dt,"
                                        + " region_code"),
                        saved.draft().joins(),
                        saved.draft().timeField(),
                        saved.draft().fields(),
                        saved.draft().dimensions(),
                        saved.draft().metrics(),
                        List.of(),
                        List.of());
        assertThatThrownBy(() ->
                        fx.service.save(
                                ModelingFixture.TENANT,
                                "sam",
                                "sql_traffic",
                                brokenSql,
                                pub.record().version()))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("缺少正在使用的列");
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        List<T> out = new java.util.ArrayList<>(a);
        out.addAll(b);
        return out;
    }
}

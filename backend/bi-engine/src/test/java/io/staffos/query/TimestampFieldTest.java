package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** A time field that also holds the time of day answers like one that holds the date only. */
class TimestampFieldTest {
    private static final QueryFixture DATES = QueryFixture.shared();
    private static final QueryFixture TIMES = timestamps();

    private static QueryFixture timestamps() {
        QueryFixture f = new QueryFixture(DatasetPolicies.NONE, TimestampFieldTest::typed);
        JdbcTemplate db = new JdbcTemplate(f.dataSource);
        for (String table : List.of("fct_trade_di", "fct_inventory_di")) {
            db.execute("ALTER TABLE " + table + " ALTER COLUMN dt SET DATA TYPE TIMESTAMP");
            db.execute("UPDATE " + table + " SET dt = DATEADD(MINUTE, 810, dt)");
        }
        return f;
    }

    private static SemanticModel typed(SemanticModel model) {
        SemanticModel.Builder b = model.toBuilder();
        for (Dataset d : model.datasets()) {
            List<Dataset.DatasetField> fields =
                    d.fields().stream()
                            .map(x ->
                                    x.key().equals("dt")
                                            ? new Dataset.DatasetField(
                                                    x.key(),
                                                    x.expr(),
                                                    "TIMESTAMP",
                                                    x.semanticType(),
                                                    x.sensitivity(),
                                                    x.dimension(),
                                                    x.description(),
                                                    x.uses())
                                            : x)
                            .toList();
            b.putDataset(
                    new Dataset(
                            d.key(),
                            d.name(),
                            d.domain(),
                            d.type(),
                            d.grain(),
                            d.dataSource(),
                            d.baseTable(),
                            d.baseAlias(),
                            d.joins(),
                            d.timeField(),
                            d.freshnessSla(),
                            fields,
                            d.baseSql(),
                            null,
                            List.of()));
        }
        return b.build();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}",
                "{'metrics':['gmv'],'time':{'grain':'day','range':{'relative':'last_week'}}}",
                "{'metrics':['gmv'],'dimensions':['channel'],"
                        + "'time':{'grain':'week','range':{'relative':'last_n_weeks','n':3}}}",
                "{'metrics':['stock_qty'],'time':{'range':{'relative':'last_week'}}}",
                "{'metrics':['stock_qty'],'time':{'grain':'day','range':{'relative':'last_week'}}}",
                "{'metrics':['stock_qty'],'dimensions':['area'],"
                        + "'time':{'grain':'month','range':{'relative':'last_n_months','n':2}}}"
            })
    void answersMatchADateField(String query) {
        var scope = DemoModel.admin("root");
        List<Map<String, Object>> expected = DATES.service.execute(Q.of(query), scope).rows();
        assertThat(expected).isNotEmpty();
        assertThat(TIMES.service.execute(Q.of(query), scope).rows()).isEqualTo(expected);
    }

    @Test
    void theColumnStaysBareInTheRangeSoIndexesApply() {
        SemanticModel model = TIMES.semantics.current();
        for (String dialect : List.of("h2", "postgres", "starrocks", "mysql")) {
            SemanticModel in =
                    model.toBuilder()
                            .putDataSource(new DataSource("warehouse", dialect, ""))
                            .build();
            String sql =
                    new SemanticCompiler(TIMES.permissions, TIMES.time)
                            .compile(
                                    Q.of(
                                            "{'metrics':['gmv'],'time':{'grain':'day','range':{'relative':'last_week'}}}"),
                                    in,
                                    DemoModel.admin("root"),
                                    new SemanticCompiler.Limits(1000, 10000))
                            .sql();
            assertThat(sql)
                    .contains("f.dt >= ", " AND f.dt < ", "CAST(f.dt AS DATE) AS period")
                    .doesNotContain("BETWEEN");
        }
    }
}

package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.compile.RelationBinding;
import io.staffos.query.compile.RelationIntegrity;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.Kind;
import io.staffos.semantic.model.OntologyAsset.Mode;
import io.staffos.semantic.model.OntologyAsset.OntologyKeyPair;
import io.staffos.semantic.model.OntologyAsset.OntologyRelation;
import io.staffos.semantic.model.OntologyAsset.Property;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.OntologyAsset.TimeBinding;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class RelationBindingTest {
    private final QueryFixture fixture = new QueryFixture();
    private final Scope admin = DemoModel.admin("ada");
    private final JdbcTemplate db = new JdbcTemplate(fixture.dataSource);
    private final RelationIntegrity check =
            new RelationIntegrity(
                    new JdbcQueryExecutor(Map.of("warehouse", fixture.dataSource)),
                    fixture.permissions);
    private static final String QUERY =
            """
            {"version":"semq/v1","metrics":["gmv"],"dimensions":["area"],
             "time":{"range":{"start":"2026-03-01","end":"2026-03-31"}}}
            """;

    private static DatasetField field(String key, String type, SemanticType role) {
        return new DatasetField(
                key, "f." + key, type, role, 0, "area".equals(key) ? "area" : null, key);
    }

    @BeforeEach
    void tables() {
        db.execute(
                "CREATE TABLE payment_day (payment_id INT,customer_id INT,dt DATE,pay_amount"
                        + " DECIMAL(38,2),is_test_account INT)");
        db.execute(
                "CREATE TABLE customer_day (version_id INT,customer_id INT,valid_from DATE,valid_to"
                        + " DATE,area VARCHAR(64))");
        db.update(
                "INSERT INTO payment_day"
                    + " VALUES(1,7,'2026-03-10',40,0),(2,7,'2026-03-15',60,0),(3,7,'2026-03-20',120,0)");
        db.update(
                "INSERT INTO customer_day"
                    + " VALUES(1,7,'2026-01-01','2026-03-15','华东'),(2,7,'2026-03-15',NULL,'华南')");
    }

    private SemanticModel model() {
        var fact =
                new Dataset(
                        "ds_trade",
                        "回款",
                        "trade",
                        DatasetType.SINGLE_TABLE,
                        "每笔",
                        "warehouse",
                        "payment_day",
                        "f",
                        List.of(),
                        "dt",
                        "",
                        List.of(
                                field("payment_id", "integer", SemanticType.IDENTIFIER),
                                field("customer_id", "integer", SemanticType.IDENTIFIER),
                                field("dt", "date", SemanticType.TIME),
                                field("pay_amount", "decimal", SemanticType.MEASURE),
                                field("is_test_account", "integer", SemanticType.IDENTIFIER)),
                        null,
                        null);
        var target =
                new Dataset(
                        "customer_history",
                        "历史",
                        "trade",
                        DatasetType.SINGLE_TABLE,
                        "每个客户版本",
                        "warehouse",
                        "customer_day",
                        "f",
                        List.of(),
                        "valid_from",
                        "",
                        List.of(
                                field("version_id", "integer", SemanticType.IDENTIFIER),
                                field("customer_id", "integer", SemanticType.IDENTIFIER),
                                field("valid_from", "date", SemanticType.TIME),
                                field("valid_to", "date", SemanticType.TIME),
                                field("area", "varchar", SemanticType.DIMENSION)),
                        null,
                        null);
        var payment =
                new OntologyAsset(
                        "p",
                        1,
                        Kind.OBJECT,
                        "payment",
                        "回款",
                        "trade",
                        "ada",
                        "ds_trade",
                        List.of("payment_id"),
                        "每笔",
                        List.of(),
                        null,
                        List.of(),
                        List.of("gmv"),
                        null,
                        null);
        var customer =
                new OntologyAsset(
                        "c",
                        1,
                        Kind.OBJECT,
                        "customer",
                        "客户",
                        "trade",
                        "ada",
                        "customer_history",
                        List.of("version_id"),
                        "每个客户版本",
                        List.of(new Property("area", "area", SemanticType.DIMENSION, "区域", null)),
                        null,
                        List.of(),
                        List.of(),
                        null,
                        null);
        return fixture.semantics.current(admin).toBuilder()
                .putDataset(fact)
                .putDataset(target)
                .putOntologyAsset(payment, "t1")
                .putOntologyAsset(customer, "t1")
                .build();
    }

    private RelationBinding bind(SemanticModel model, Mode mode, String at) {
        var link =
                new OntologyAsset(
                        "r",
                        1,
                        Kind.RELATION,
                        "region",
                        "回款地区",
                        "trade",
                        "ada",
                        null,
                        List.of(),
                        null,
                        List.of(),
                        null,
                        List.of(),
                        List.of(),
                        new OntologyRelation(
                                new Ref(Kind.OBJECT, "p", 1),
                                new Ref(Kind.OBJECT, "c", 1),
                                List.of(new OntologyKeyPair("customer_id", "customer_id")),
                                Cardinality.MANY_TO_ONE,
                                false,
                                new TimeBinding(
                                        mode,
                                        mode == Mode.AT_EVENT ? "dt" : null,
                                        "valid_from",
                                        "valid_to",
                                        "Asia/Shanghai",
                                        "DATE")),
                        null);
        return RelationBinding.resolve(model, admin, fixture.permissions, link, at);
    }

    @Test
    void observationDayRemainsTypedAndBoundOnEveryDialect() {
        var at = java.time.LocalDate.of(2026, 3, 15);
        for (String dialect :
                List.of(
                        "h2",
                        "postgres",
                        "mysql",
                        "sqlserver",
                        "oracle",
                        "clickhouse",
                        "starrocks",
                        "doris")) {
            var model =
                    model().toBuilder()
                            .putDataSource(
                                    new io.staffos.semantic.model.DataSource(
                                            "warehouse", dialect, ""))
                            .build();
            var binding = bind(model, Mode.AS_OF, at.toString());
            var view = binding.apply(model, "area", admin, fixture.permissions);
            var compiled =
                    fixture.service.compile(fixture.service.parser().parse(QUERY), view, admin);
            assertThat(compiled.sql()).doesNotContain(at.toString());
            assertThat(compiled.params().stream().filter(at::equals).count()).isEqualTo(2);
            if (dialect.equals("clickhouse")) {
                assertThat(compiled.sql())
                        .contains(
                                "bi_related.valid_from <= CAST(? AS Date)",
                                "CAST(? AS Date) < bi_related.valid_to");
            }
            assertThat(compiled.sql().chars().filter(c -> c == '?').count())
                    .isEqualTo(compiled.params().size());
        }
    }

    @Test
    void eventDateUsesHalfOpenIntervalsAndDoesNotRepeatFacts() {
        var source = model();
        var rel = bind(source, Mode.AT_EVENT, null);
        check.relation(source, admin, rel);
        var bound = rel.apply(source, "area", admin, fixture.permissions);
        var result =
                fixture.service
                        .allRows(fixture.service.parser().parse(QUERY), bound, admin)
                        .result();
        assertThat(result.rows())
                .containsExactlyInAnyOrder(
                        Map.of("area", "华东", "gmv", 40.0), Map.of("area", "华南", "gmv", 180.0));
        assertThat(result.lineage().datasets()).contains("ds_trade", "customer_history");
        assertThat(result.sql()).contains("valid_from <= f.dt", "f.dt < bi_related.valid_to");
        assertThat(
                        fixture.service.values(
                                "area",
                                bound.dataset("ds_trade").orElseThrow(),
                                bound,
                                admin,
                                List.of()))
                .isEmpty();
    }

    @Test
    void observationIsBoundTwiceAndDifferentDatesDoNotShareAnAnswer() {
        var model = model();
        assertThatThrownBy(() -> bind(model, Mode.AS_OF, null)).isInstanceOf(BiException.class);
        SemanticQuery q = fixture.service.parser().parse(QUERY);
        var a =
                bind(model, Mode.AS_OF, "2026-03-14")
                        .apply(model, "area", admin, fixture.permissions);
        var b =
                bind(model, Mode.AS_OF, "2026-03-15")
                        .apply(model, "area", admin, fixture.permissions);
        var old = fixture.service.execute(q, a, admin);
        var next = fixture.service.execute(q, b, admin);
        assertThat(old.rows()).containsExactly(Map.of("area", "华东", "gmv", 220.0));
        assertThat(next.rows()).containsExactly(Map.of("area", "华南", "gmv", 220.0));
        assertThat(next.sql()).doesNotContain("2026-03-15");
        assertThat(next.lineage().queryFingerprint())
                .isNotEqualTo(old.lineage().queryFingerprint());
    }

    @Test
    void rejectOverlapGapAndMissingForeignKeys() {
        var m = model();
        var r = bind(m, Mode.AT_EVENT, null);
        db.update("UPDATE customer_day SET valid_to='2026-03-16' WHERE version_id=1");
        assertThatThrownBy(() -> check.relation(m, admin, r)).hasMessageContaining("重叠");
        db.update("UPDATE customer_day SET valid_to='2026-03-10' WHERE version_id=1");
        assertThatThrownBy(() -> check.relation(m, admin, r)).hasMessageContaining("空档");
        db.update("UPDATE customer_day SET valid_to='2026-03-15' WHERE version_id=1");
        db.update("UPDATE payment_day SET customer_id=9 WHERE payment_id=1");
        assertThatThrownBy(() -> check.relation(m, admin, r)).hasMessageContaining("未匹配");
    }

    @Test
    void centsSurviveCompilationAndJdbcConversion() {
        db.update("UPDATE payment_day SET pay_amount=100000000000000000.01 WHERE payment_id=1");
        var q = fixture.service.parser().parse(QUERY.replace(",\"dimensions\":[\"area\"]", ""));
        var result = fixture.service.allRows(q, model(), admin, true).result();
        assertThat(result.rows().getFirst().get("gmv"))
                .isEqualTo(new BigDecimal("100000000000000180.01"));
        assertThatThrownBy(() -> fixture.service.stored(result.resultId(), admin))
                .isInstanceOf(BiException.class);
    }
}

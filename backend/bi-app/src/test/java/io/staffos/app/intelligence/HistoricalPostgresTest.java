package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.BusinessProfile;
import io.staffos.semantic.model.OntologyAsset.Kind;
import io.staffos.semantic.model.OntologyAsset.Mode;
import io.staffos.semantic.model.OntologyAsset.OntologyKeyPair;
import io.staffos.semantic.model.OntologyAsset.OntologyRelation;
import io.staffos.semantic.model.OntologyAsset.Property;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.OntologyAsset.TimeBinding;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** 同一套逐行对照同时覆盖 H2 与独立回环 PostgreSQL。临时表随独立连接释放。 */
class HistoricalPostgresTest {
    private static final Scope ADMIN = DemoModel.admin("ada");
    private static final String AT = "2026-03-12T10:00:00";
    private static final List<OntologyKeyPair> KEYS =
            List.of(
                    new OntologyKeyPair("company", "company"),
                    new OntologyKeyPair("member_no", "member_no"));
    private static final BusinessProfile PROFILE =
            new BusinessProfile(
                    "members",
                    "发生时间",
                    "natural",
                    "Asia/Shanghai",
                    "CNY",
                    null,
                    List.of(),
                    List.of(),
                    List.of());
    private static final List<String> GRAIN = List.of("company", "event_id");
    private static final OntologyAsset HEAD = object("income", "ds_trade", "gmv");
    private static final OntologyAsset BACK = object("refund", "ds_adjustment", "refund_amount");
    private static final OntologyAsset HISTORY =
            new OntologyAsset(
                    "history",
                    1,
                    Kind.OBJECT,
                    "history",
                    "归属历史",
                    "trade",
                    "ada",
                    "member_area",
                    List.of("company", "member_no", "valid_from"),
                    "对象版本",
                    List.of(new Property("area", "area", SemanticType.DIMENSION, "地区", null)),
                    null,
                    List.of(),
                    List.of(),
                    null,
                    PROFILE);

    private final PermissionEngine permissions = new PermissionEngine();
    private final SemanticCompiler compiler =
            new SemanticCompiler(
                    permissions,
                    new TimeResolver(Clock.systemUTC(), ZoneId.of("Asia/Shanghai"), 1));
    private JdbcTemplate db;
    private JdbcQueryExecutor executor;
    private OntologyPaths paths;
    private SemanticModel model;

    private static OntologyAsset object(String id, String dataset, String metric) {
        return new OntologyAsset(
                id,
                1,
                Kind.OBJECT,
                id,
                id,
                "trade",
                "ada",
                dataset,
                GRAIN,
                "业务事件",
                List.of(),
                null,
                List.of(),
                List.of(metric),
                null,
                PROFILE);
    }

    private static Ref ref(OntologyAsset object) {
        return OntologyPaths.ref(object);
    }

    private static OntologyAsset relation(
            OntologyAsset source, Mode mode, String at, List<OntologyKeyPair> columns) {
        String id = source.id() + "_" + mode.name().toLowerCase(java.util.Locale.ROOT);
        return new OntologyAsset(
                id,
                1,
                Kind.RELATION,
                id,
                id,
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
                        ref(source),
                        ref(HISTORY),
                        columns,
                        Cardinality.MANY_TO_ONE,
                        false,
                        new TimeBinding(
                                mode,
                                mode == Mode.AT_EVENT ? at : null,
                                "valid_from",
                                "valid_to",
                                "Asia/Shanghai",
                                "TIMESTAMP")),
                null);
    }

    private static DatasetField column(String key, String type, SemanticType role) {
        return new DatasetField(
                key, "f." + key, type, role, 0, key.equals("area") ? "area" : null, key);
    }

    private static Dataset dataset(
            String key, String table, List<DatasetField> fields, String time) {
        return new Dataset(
                key,
                key,
                "trade",
                DatasetType.SINGLE_TABLE,
                key,
                "warehouse",
                table,
                "f",
                List.of(),
                time,
                "",
                fields,
                null,
                null,
                List.of());
    }

    private static Dataset facts(String key, String table, String amount) {
        return dataset(
                key,
                table,
                List.of(
                        column("company", "int", SemanticType.IDENTIFIER),
                        column("event_id", "int", SemanticType.IDENTIFIER),
                        column("member_no", "int", SemanticType.IDENTIFIER),
                        column("dt", "timestamp", SemanticType.TIME),
                        column("other_dt", "timestamp", SemanticType.TIME),
                        column(amount, "decimal", SemanticType.MEASURE),
                        column("is_test_account", "int", SemanticType.IDENTIFIER)),
                "dt");
    }

    private static SemanticModel source(String dialect) {
        var base = DemoModel.load(LocalDate.of(2026, 3, 28));
        var existing = base.caliber("refund_amount@v1").orElseThrow();
        var tab =
                dataset(
                        "member_area",
                        "member_history",
                        List.of(
                                column("company", "int", SemanticType.IDENTIFIER),
                                column("member_no", "int", SemanticType.IDENTIFIER),
                                column("valid_from", "timestamp", SemanticType.TIME),
                                column("valid_to", "timestamp", SemanticType.TIME),
                                column("area", "varchar", SemanticType.DIMENSION)),
                        "valid_from");
        var builder =
                base.toBuilder()
                        .removeMetric("order_cnt")
                        .removeMetric("pay_cvr")
                        .putDataSource(new DataSource("warehouse", dialect, ""))
                        .putDataset(facts("ds_trade", "payment_log", "pay_amount"))
                        .putDataset(facts("ds_adjustment", "reversal_log", "refund_amount"))
                        .putDataset(tab)
                        .putCaliber(
                                new MetricCaliber(
                                        existing.id(),
                                        existing.metric(),
                                        existing.version(),
                                        "ds_adjustment",
                                        existing.aggregation(),
                                        null,
                                        null,
                                        existing.filters(),
                                        "dt",
                                        existing.additivity(),
                                        existing.scenario(),
                                        existing.effectiveFrom(),
                                        existing.effectiveTo(),
                                        existing.status(),
                                        existing.approver(),
                                        null,
                                        null,
                                        null,
                                        null))
                        .putOntologyAsset(HEAD, "t1")
                        .putOntologyAsset(BACK, "t1")
                        .putOntologyAsset(HISTORY, "t1");
        for (var fact : List.of(HEAD, BACK)) {
            for (var mode : List.of(Mode.AT_EVENT, Mode.AS_OF)) {
                builder.putOntologyAsset(relation(fact, mode, "dt", KEYS), "t1");
            }
        }
        return builder.build().forTenant("t1");
    }

    private void prepare(Connection connection, String dialect) {
        var pool = new SingleConnectionDataSource(connection, true);
        db = new JdbcTemplate(pool);
        executor = new JdbcQueryExecutor(Map.of("warehouse", pool));
        model = source(dialect);
        var jdbc = JdbcClient.create(pool);
        // 仅模拟冻结介质声明及审批元数据；权限、校验 SQL、证据摘要、查询编译与执行使用真实实现。
        var frozen =
                new FrozenSources(jdbc, null) {
                    @Override
                    public Optional<Batch> find(Scope scope, Dataset dataset) {
                        return Optional.of(new Batch("frozen_" + dataset.key(), "IMMUTABLE", 1));
                    }
                };
        paths =
                new OntologyPaths(
                        jdbc, frozen, permissions, executor, new InMemorySemanticRepository(model));
        db.execute(
                "CREATE TEMPORARY TABLE ontology_release(tenant VARCHAR(50), id VARCHAR(50),state"
                        + " VARCHAR(20))");
        db.execute(
                "CREATE TEMPORARY TABLE ontology_certificate(tenant VARCHAR(50), id VARCHAR(50),rev"
                        + " INT,observed VARCHAR(50),binding_ref VARCHAR(100),bundle_id"
                        + " VARCHAR(50),valid_until TIMESTAMP)");
        db.execute("INSERT INTO ontology_release VALUES('t1','checked','PUBLISHED')");
        // MySQL 同一条查询不能多次引用临时表，使用独立空库，重名时建表失败即停止。
        String create = "mysql".equals(dialect) ? "CREATE TABLE " : "CREATE TEMPORARY TABLE ";
        db.execute(
                create
                        + "member_history(company INT,member_no INT,valid_from"
                        + " TIMESTAMP,valid_to TIMESTAMP,area VARCHAR(32))");
        db.execute(
                create
                        + "payment_log(company INT,event_id INT,member_no INT,dt"
                        + " TIMESTAMP,other_dt TIMESTAMP,pay_amount DECIMAL(18,2),is_test_account"
                        + " INT)");
        db.execute(
                create
                        + "reversal_log(company INT,event_id INT,member_no INT,dt"
                        + " TIMESTAMP,other_dt TIMESTAMP,refund_amount"
                        + " DECIMAL(18,2),is_test_account INT)");
        db.execute(
                """
                INSERT INTO member_history VALUES
                (1,7,'2026-03-01 00:00:00','2026-03-12 09:00:00','N'),
                (1,7,'2026-03-12 09:00:00','2026-03-12 10:00:00','E'),
                (1,7,'2026-03-12 10:00:00',NULL,'S'),
                (2,7,'2026-03-01 00:00:00',NULL,'W')
                """);
        db.execute(
                """
                INSERT INTO payment_log VALUES
                (1,1,7,'2026-03-12 08:59:59',NULL,40,0),
                (1,2,7,'2026-03-12 09:00:00',NULL,60,0),
                (1,3,7,'2026-03-12 10:00:00',NULL,20,0),
                (2,1,7,'2026-03-12 10:00:00',NULL,40,0)
                """);
        db.execute(
                """
                INSERT INTO reversal_log VALUES
                (1,1,7,'2026-03-12 08:30:00',NULL,5,0),
                (1,2,7,'2026-03-12 09:59:59',NULL,12,0),
                (2,1,7,'2026-03-12 10:00:00',NULL,4,0)
                """);
    }

    private void certify(OntologyAsset link, String at) {
        paths.validateData(model, ADMIN, link, at);
        db.update(
                "INSERT INTO ontology_certificate VALUES ('t1',?,1,?,?,'checked',?)",
                link.id(),
                OntologyPaths.observed(link, at),
                paths.binding(model, ADMIN, link, true),
                Timestamp.from(Instant.now().plusSeconds(300)));
    }

    private static List<Ref> links(Mode mode) {
        return List.of(
                ref(relation(BACK, mode, "dt", KEYS)), ref(relation(HEAD, mode, "dt", KEYS)));
    }

    private HistoricalProjection project(List<Ref> links, String at) {
        return paths.project(model, ADMIN, List.of(HEAD, BACK), links, List.of(), "area", at);
    }

    private CompiledQuery compile(HistoricalProjection result) {
        var query =
                new QueryParser()
                        .parse(
                                """
                                {"version":"semq/v1","metrics":["gmv","refund_amount"],"dimensions":["area"],
                                 "time":{"range":{"start":"2026-03-01","end":"2026-03-31"}}}
                                """);
        var q =
                compiler.compile(
                        query, result.view(), ADMIN, new SemanticCompiler.Limits(100, 100));
        assertThat(q.datasets())
                .containsExactlyInAnyOrder("member_area", "ds_trade", "ds_adjustment");
        assertThat(q.sql())
                .contains("UNION ALL", "member_history")
                .doesNotContain("JOIN payment_log", "JOIN reversal_log");
        return q;
    }

    private List<Map<String, Object>> execute(CompiledQuery query) {
        return executor.execute(
                        query.dataSource(), query.sql(), query.params(), Duration.ofSeconds(8), 100)
                .rows();
    }

    private void checkBothModes() {
        for (var mode : List.of(Mode.AT_EVENT, Mode.AS_OF)) {
            String at = mode == Mode.AS_OF ? AT : null;
            for (var fact : List.of(HEAD, BACK)) {
                certify(relation(fact, mode, "dt", KEYS), at);
            }
        }
        checkCalculations();
        var route = project(links(Mode.AT_EVENT), null);
        assertThat(route.references())
                .containsExactlyInAnyOrder(
                        links(Mode.AT_EVENT).getFirst(),
                        links(Mode.AT_EVENT).getLast(),
                        ref(HISTORY));
        var events = compile(route);
        var rows = execute(events);
        assertThat(rows)
                .hasSize(4)
                .contains(
                        Map.of("area", "N", "gmv", 40.0, "refund_amount", 5.0),
                        Map.of("area", "E", "gmv", 60.0, "refund_amount", 12.0),
                        Map.of("area", "W", "gmv", 40.0, "refund_amount", 4.0));
        assertThat(
                        rows.stream()
                                .filter(row -> row.get("area").equals("S"))
                                .findFirst()
                                .orElseThrow())
                .containsEntry("gmv", 20.0)
                .containsEntry("refund_amount", null);
        var observed = compile(project(links(Mode.AS_OF), AT));
        assertThat(observed.fingerprint()).isNotEqualTo(events.fingerprint());
        assertThat(observed.sql()).doesNotContain(AT);
        assertThat(observed.params().stream().filter(LocalDateTime.parse(AT)::equals).count())
                .isEqualTo(4);
        assertThat(execute(observed))
                .containsExactlyInAnyOrder(
                        Map.of("area", "S", "gmv", 120.0, "refund_amount", 17.0),
                        Map.of("area", "W", "gmv", 40.0, "refund_amount", 4.0));
        assertThatThrownBy(() -> project(links(Mode.AS_OF), "2026-03-12T09:00:00"))
                .isInstanceOf(BiException.class);
        db.update(
                "UPDATE ontology_certificate SET valid_until=? WHERE id=?",
                Timestamp.from(Instant.now().minusSeconds(300)),
                links(Mode.AS_OF).getFirst().id());
        assertThatThrownBy(() -> project(links(Mode.AS_OF), AT)).hasMessageContaining("有效验证");
        db.update("UPDATE member_history SET valid_to='2026-03-12 10:01:00' WHERE area='N'");
        assertThatThrownBy(() ->
                        paths.validateData(
                                model, ADMIN, relation(HEAD, Mode.AT_EVENT, "dt", KEYS), null))
                .hasMessageContaining("重叠");
    }

    private void checkCalculations() {
        certify(HEAD, null);
        certify(BACK, null);
        var service =
                new QueryService(
                        new InMemorySemanticRepository(model),
                        compiler,
                        executor,
                        new ResultCache(Clock.systemUTC(), Duration.ofMinutes(3), 64),
                        new ResultStore(100),
                        QueryLimits.DEFAULTS,
                        ObservationRegistry.NOOP);
        var planner = new BusinessQuery(paths, permissions, service);
        var measures =
                List.of(
                        new BusinessQuery.Measure(ref(HEAD), "gmv"),
                        new BusinessQuery.Measure(ref(BACK), "refund_amount"));
        var day = LocalDate.parse("2026-03-12");
        var total =
                new BusinessQuery.Selection(
                        "test",
                        List.of(),
                        measures,
                        null,
                        null,
                        null,
                        null,
                        null,
                        day,
                        day,
                        List.of(),
                        "DIFFERENCE",
                        null);
        assertThatThrownBy(() -> planner.plan(model, ADMIN, total, null))
                .hasMessageContaining("尚未启用");
        planner.pilots(t -> true, t -> true);
        var delta = planner.plan(model, ADMIN, total, null);
        var totals = service.execute(delta.query(), delta.view(), ADMIN).rows();
        assertThat(totals).hasSize(1);
        assertThat(totals.getFirst())
                .containsEntry("gmv", 160.0)
                .containsEntry("refund_amount", 21.0)
                .containsEntry("calculated_value", 139.0);
        var ratio =
                new BusinessQuery.Selection(
                        "test",
                        List.of(),
                        measures,
                        "area",
                        null,
                        null,
                        null,
                        null,
                        day,
                        day,
                        links(Mode.AT_EVENT),
                        "RATIO",
                        "day");
        var grouped = planner.plan(model, ADMIN, ratio, null);
        var rows = service.execute(grouped.query(), grouped.view(), ADMIN).rows();
        assertThat(rows).hasSize(4);
        assertThat(rows)
                .anySatisfy(r ->
                        assertThat(r)
                                .containsEntry("area", "S")
                                .containsEntry("metric_ratio", null));
        assertThat(rows)
                .anySatisfy(r ->
                        assertThat(r)
                                .containsEntry("area", "E")
                                .containsEntry("metric_ratio", 5.0));
    }

    @Test
    void multiBranchHistory() throws SQLException {
        try (var connection =
                DriverManager.getConnection(
                        "jdbc:h2:mem:dual_history;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                        "sa",
                        "")) {
            prepare(connection, "h2");
            checkBothModes();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BI_HISTORY_PG_PORT", matches = "[0-9]{4,5}")
    void realPostgreSqlTemporaryTables() throws SQLException {
        String url =
                "jdbc:postgresql://127.0.0.1:"
                        + Integer.parseInt(System.getenv("BI_HISTORY_PG_PORT"))
                        + "/p2_history";
        try (var connection =
                DriverManager.getConnection(
                        url, "p2_eval", System.getenv("BI_HISTORY_PG_PASSWORD"))) {
            prepare(connection, "postgres");
            checkBothModes();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BI_HISTORY_MYSQL_PORT", matches = "[0-9]{4,5}")
    void realMySqlIsolatedDatabase() throws SQLException {
        var url =
                "jdbc:mysql://127.0.0.1:"
                        + Integer.parseInt(System.getenv("BI_HISTORY_MYSQL_PORT"))
                        + "/p2_history?connectionTimeZone=LOCAL";
        try (var connection =
                DriverManager.getConnection(
                        url, "p2_eval", System.getenv("BI_HISTORY_MYSQL_PASSWORD"))) {
            prepare(connection, "mysql");
            checkBothModes();
        }
    }

    @Test
    void incompleteRolesMismatchedEvidenceAndRestrictedTargetsStopBeforeExecution()
            throws SQLException {
        try (var connection =
                DriverManager.getConnection(
                        "jdbc:h2:mem:restricted_history;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                        "sa",
                        "")) {
            prepare(connection, "h2");
            var event = links(Mode.AT_EVENT);
            var outside = new Scope("t2", "w1", "ada", ADMIN.roles(), Map.of(), 3);
            assertThatThrownBy(() ->
                            paths.project(
                                    model,
                                    outside,
                                    List.of(HEAD, BACK),
                                    event,
                                    List.of(),
                                    "area",
                                    null))
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("失效");
            assertThatThrownBy(() -> project(List.of(event.getFirst()), null))
                    .hasMessageContaining("每个独立事实");
            assertThatThrownBy(() -> project(List.of(event.getFirst(), event.getFirst()), null))
                    .hasMessageContaining("多条归属");
            assertThatThrownBy(() ->
                            project(List.of(event.getFirst(), links(Mode.AS_OF).getLast()), null))
                    .hasMessageContaining("同一目标");
            assertThatThrownBy(() ->
                            paths.project(
                                    model,
                                    ADMIN,
                                    List.of(HEAD, BACK),
                                    event,
                                    List.of("ds_trade", "ds_adjustment"),
                                    "area",
                                    null))
                    .isInstanceOf(BiException.class);
            assertThatThrownBy(() ->
                            paths.bind(
                                    model,
                                    ADMIN,
                                    relation(HEAD, Mode.AT_EVENT, "other_dt", KEYS),
                                    null))
                    .hasMessageContaining("发生时间");
            assertThatThrownBy(() ->
                            paths.bind(
                                    model,
                                    ADMIN,
                                    relation(HEAD, Mode.AT_EVENT, "dt", List.of(KEYS.getLast())),
                                    null))
                    .hasMessageContaining("完整自然键");
            assertThatThrownBy(() ->
                            paths.bind(
                                    model,
                                    DemoModel.analyst("alice", "N"),
                                    relation(HEAD, Mode.AT_EVENT, "dt", KEYS),
                                    null))
                    .hasMessageContaining("行权限");
            certify(relation(HEAD, Mode.AT_EVENT, "dt", KEYS), null);
            assertThatThrownBy(() -> project(event, null)).hasMessageContaining("有效验证");
            db.update("UPDATE reversal_log SET company=3 WHERE company=2");
            assertThatThrownBy(() ->
                            paths.validateData(
                                    model, ADMIN, relation(BACK, Mode.AT_EVENT, "dt", KEYS), null))
                    .hasMessageContaining("未匹配");
        }
    }
}

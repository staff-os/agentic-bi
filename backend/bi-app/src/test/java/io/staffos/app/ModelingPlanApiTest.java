package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.app.intelligence.DatabasePlans;
import io.staffos.app.intelligence.ModelingPlan;
import io.staffos.app.intelligence.ModelingPlan.ApplyPlan;
import io.staffos.app.intelligence.ModelingPlan.ModelingCatalog;
import io.staffos.app.intelligence.ModelingPlan.PlanCandidate;
import io.staffos.app.intelligence.ModelingPlan.StartPlan;
import io.staffos.app.intelligence.ModelingPlan.State;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.service.SemanticRepository;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:databasePlans;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class ModelingPlanApiTest extends IsolatedApiTestSupport {
    private static final String PLANS = "/api/v1/modeling/plans";
    private static final String CATALOG = "/api/v1/modeling/catalog";
    @Autowired DatabasePlans plans;
    @Autowired QueryService queries;
    @Autowired DataSourceService sources;
    @Autowired ModelingService modeling;
    @Autowired SemanticRepository semantics;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate metadata;

    private static final class Warehouse extends DriverManagerDataSource {
        private final AtomicInteger connections = new AtomicInteger();
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private volatile boolean pause;

        Warehouse(String id) {
            super(
                    "jdbc:h2:mem:"
                            + id
                            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                    "sa",
                    "");
        }

        @Override
        public Connection getConnection() throws SQLException {
            connections.incrementAndGet();
            if (pause) {
                started.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new SQLException("等待释放探测超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException(e);
                }
            }
            return super.getConnection();
        }
    }

    private Warehouse warehouse(String id) {
        var pool = new Warehouse(id);
        var jdbc = new JdbcTemplate(pool);
        jdbc.execute("CREATE TABLE dim_depot (code INTEGER PRIMARY KEY, area VARCHAR(20))");
        jdbc.execute(
                "CREATE TABLE fct_issue(issue_id INT PRIMARY KEY,site_id INT REFERENCES"
                        + " dim_depot(code),dt DATE, material_amount DECIMAL(14,2),mobile"
                        + " VARCHAR(24))");
        jdbc.execute("COMMENT ON COLUMN fct_issue.material_amount IS '发出金额（元）'");
        jdbc.execute(
                "CREATE TABLE fct_recovery(recovery_id INT PRIMARY KEY,dt DATE,recovery_amount"
                        + " DECIMAL(14,2))");
        jdbc.execute("COMMENT ON COLUMN fct_recovery.recovery_amount IS '回收金额（元）'");
        jdbc.execute(
                "CREATE TABLE bridge_issue_tag(issue_id INT,tag_id INT,PRIMARY"
                        + " KEY(issue_id,tag_id))");
        jdbc.execute("INSERT INTO dim_depot VALUES (1,'东区')");
        jdbc.execute("INSERT INTO fct_issue VALUES (1,1,'2026-12-11',8,'13900000001')");
        jdbc.execute("INSERT INTO fct_recovery VALUES (1,'2026-12-11',2)");
        sources.registerBuiltIn(
                new DataSourceService.BuiltIn(id, "物料", "", DataSourceType.H2, pool));
        sources.test("*", id);
        sources.sync("*", id);
        pool.connections.set(0);
        return pool;
    }

    private ModelingCatalog catalog(String token, String source) throws Exception {
        String json =
                mvc.perform(as(get(CATALOG).param("dataSource", source), token))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return mapper.readValue(json, ModelingCatalog.class);
    }

    private ModelingPlan start(String token, StartPlan request) throws Exception {
        return read(
                mvc.perform(json(post(PLANS), token, mapper.writeValueAsString(request)))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
    }

    private ModelingPlan read(String body) {
        return mapper.readValue(body, ModelingPlan.class);
    }

    private ModelingPlan invoke(String token, String id, String action, Object value)
            throws Exception {
        return read(
                mvc.perform(
                                json(
                                        post(PLANS + "/" + id + "/" + action),
                                        token,
                                        mapper.writeValueAsString(value)))
                        .andExpect(status().is2xxSuccessful())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
    }

    private ModelingPlan await(String token, String id, State expected) throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        ModelingPlan row;
        do {
            row = read(body(as(get(PLANS + "/" + id), token)));
            if (!Set.of(State.QUEUED, State.RUNNING, State.APPLYING).contains(row.state())) {
                break;
            }
            Thread.sleep(60);
        } while (System.nanoTime() < deadline);
        assertThat(row.state()).as("%s %s", row.message(), row.results()).isEqualTo(expected);
        return row;
    }

    private static List<String> ready(ModelingPlan row) {
        return row.candidates().stream()
                .filter(c -> "READY".equals(c.status()))
                .map(PlanCandidate::key)
                .toList();
    }

    private StartPlan request(String token, String key, boolean probe) throws Exception {
        return new StartPlan(
                "plan_" + key,
                key,
                "trade",
                catalog(token, key).revision(),
                List.of(),
                probe,
                List.of("回收金额"),
                List.of(),
                60);
    }

    @Test
    void wholeCatalogWithoutProbeWritesOnlyConfirmedIndependentDrafts() throws Exception {
        String sam = token("sam");
        var pool = warehouse("p1_meta");
        var req = request(sam, "p1_meta", false);
        var id = start(sam, req).id();
        var review = await(sam, id, State.READY);
        assertThat(review.completed()).isEqualTo(4);
        assertThat(review.candidates()).hasSize(4);
        assertThat(ready(review)).as("%s", review.candidates()).hasSize(2);
        assertThat(review.candidates().getFirst().goals()).contains("回收金额");
        assertThat(review.candidates().getFirst().metrics()).isNotEmpty();
        assertThat(review.candidates().getFirst().terms())
                .anyMatch(t ->
                        t.name().equals("回收金额")
                                && t.alias().equals("recovery amount")
                                && t.basis().equals("字段分词"));
        assertThat(mapper.writeValueAsString(review)).doesNotContain("13900000001", "mobile");
        assertThat(pool.connections.get()).isZero();
        assertThat(modeling.usingDataSource(req.dataSource())).isEmpty();
        assertThat(start(sam, req).id()).isEqualTo(id);
        assertThat(body(as(get(PLANS), sam))).contains(id);
        mvc.perform(json(post(PLANS), sam, mapper.writeValueAsString(req).replace("回收金额", "其他目标")))
                .andExpect(status().isConflict());
        var keys = ready(review);
        var selection = new ApplyPlan(review.signature(), keys);
        mvc.perform(
                        json(
                                post(PLANS + "/" + id + "/apply"),
                                sam,
                                mapper.writeValueAsString(new ApplyPlan("forged", keys))))
                .andExpect(status().isConflict());
        var blocked =
                review.candidates().stream()
                        .filter(c -> "BLOCKED".equals(c.status()))
                        .findFirst()
                        .orElseThrow();
        mvc.perform(
                        json(
                                post(PLANS + "/" + id + "/apply"),
                                sam,
                                mapper.writeValueAsString(
                                        new ApplyPlan(review.signature(), List.of(blocked.key())))))
                .andExpect(status().isBadRequest());
        invoke(sam, id, "apply", new ApplyPlan(review.signature(), List.of(keys.getFirst())));
        assertThat(await(sam, id, State.PARTIAL).results()).hasSize(1);
        invoke(sam, id, "apply", selection);
        invoke(sam, id, "apply", selection);
        var done = await(sam, id, State.COMPLETED);
        assertThat(done.results()).hasSize(2);
        assertThat(modeling.usingDataSource(req.dataSource())).hasSize(2);
        for (String key : keys) {
            assertThat(modeling.get("t1", key).status()).isEqualTo("DRAFT");
            assertThat(semantics.forTenant("t1").dataset(key)).isEmpty();
        }
        assertThat(pool.connections.get()).isZero();
        sources.sync("*", req.dataSource());
        assertThat(await(sam, id, State.STALE).candidates()).isEmpty();
        mvc.perform(
                        json(
                                post(PLANS + "/" + id + "/apply"),
                                sam,
                                mapper.writeValueAsString(selection)))
                .andExpect(status().isConflict());
    }

    @Test
    void cancellationKeepsSourceSlotUntilJdbcReturnsAndResumes() throws Exception {
        String sam = token("sam");
        var pool = warehouse("p1_interrupt");
        var req = request(sam, "p1_interrupt", true);
        pool.pause = true;
        String id = start(sam, req).id();
        try {
            assertThat(pool.started.await(15, TimeUnit.SECONDS)).isTrue();
            invoke(sam, id, "cancel", Map.of());
            mvc.perform(
                            json(
                                    post(PLANS),
                                    sam,
                                    mapper.writeValueAsString(req)
                                            .replace("plan_p1_interrupt", "other_request")))
                    .andExpect(status().isTooManyRequests());
        } finally {
            pool.pause = false;
            pool.release.countDown();
        }
        assertThat(await(sam, id, State.CANCELLED).candidates()).isEmpty();
        assertThat(modeling.usingDataSource(req.dataSource())).isEmpty();
        invoke(sam, id, "resume", Map.of());
        var row = await(sam, id, State.READY);
        assertThat(ready(row)).hasSize(2);
        invoke(sam, id, "apply", new ApplyPlan(row.signature(), ready(row)));
        assertThat(await(sam, id, State.COMPLETED).results()).hasSize(2);
        assertThat(
                        modeling.usingDataSource(req.dataSource()).stream()
                                .mapToInt(d -> d.draft().joins().size())
                                .sum())
                .isEqualTo(1);
    }

    @Test
    void enforcesOwnerTenantScopeAndCatalogBoundaries() throws Exception {
        var sam = token("sam");
        var other = token("ada");
        var analyst = token("alice");
        warehouse("p1_boundaries");
        var req = request(sam, "p1_boundaries", false);
        var id = start(sam, req).id();
        await(sam, id, State.READY);
        mvc.perform(as(get(PLANS + "/" + id), other)).andExpect(status().isNotFound());
        mvc.perform(as(get(PLANS + "/" + id), analyst)).andExpect(status().isForbidden());
        mvc.perform(as(get(CATALOG).param("dataSource", req.dataSource()), analyst))
                .andExpect(status().isForbidden());
        var actor = DemoModel.steward("sam");
        for (var scope :
                List.of(
                        new Scope("t2", "w1", "sam", Set.of(Scope.ADMIN), Map.of(), 3),
                        new Scope(
                                actor.tenant(),
                                actor.workspace(),
                                actor.userId(),
                                actor.roles(),
                                actor.attributes(),
                                0))) {
            assertThatThrownBy(() -> plans.get(scope, id)).isInstanceOf(BiException.class);
        }
        String raw = mapper.writeValueAsString(req);
        mvc.perform(
                        json(
                                post(PLANS),
                                sam,
                                raw.replace("\"tables\":[]", "\"tables\":[\"other.unknown\"]")))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        json(
                                post(PLANS),
                                sam,
                                raw.replace("\"budgetSeconds\":60", "\"budgetSeconds\":1000")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void retriesFailedItemsWithoutRewritingOtherDrafts() throws Exception {
        String sam = token("sam");
        warehouse("p1_conflict");
        var req = request(sam, "p1_conflict", false);
        var row = await(sam, start(sam, req).id(), State.READY);
        var keys = ready(row);
        assertThat(keys).hasSize(2);
        var occupied = keys.getFirst();
        var existing =
                modeling.create(
                        "t1",
                        "ada",
                        new ModelingService.CreateRequest(
                                occupied, "保留的人工模型", null, "trade", req.dataSource(), "fct_issue"));
        var selection = new ApplyPlan(row.signature(), keys);
        invoke(sam, row.id(), "apply", selection);
        var partial = await(sam, row.id(), State.PARTIAL);
        assertThat(partial.results())
                .extracting(r -> r.status().name())
                .containsExactlyInAnyOrder("FAILED", "CREATED");
        assertThat(modeling.get("t1", occupied).draft().name()).isEqualTo("保留的人工模型");
        var before = modeling.get("t1", keys.getLast());
        modeling.delete("t1", existing.key());
        invoke(sam, row.id(), "apply", selection);
        var completed = await(sam, row.id(), State.COMPLETED);
        assertThat(completed.results()).hasSize(2);
        assertThat(modeling.get("t1", keys.getLast())).isEqualTo(before);
    }

    @Test
    void expiryAndLateReturnCannotCompleteAnOldAttempt() throws Exception {
        String sam = token("sam");
        var pool = warehouse("p1_expiry");
        var req = request(sam, "p1_expiry", true);
        pool.pause = true;
        String id = start(sam, req).id();
        try {
            assertThat(pool.started.await(15, TimeUnit.SECONDS)).isTrue();
            metadata.update("UPDATE database_modeling_plan SET deadline=created_at WHERE id=?", id);
        } finally {
            pool.pause = false;
            pool.release.countDown();
        }
        assertThat(await(sam, id, State.TIMED_OUT).candidates()).isEmpty();
        metadata.update(
                "UPDATE database_modeling_plan SET state='RUNNING',lease_until=created_at WHERE"
                        + " id=?",
                id);
        invoke(sam, id, "resume", Map.of());
        var resumed = await(sam, id, State.READY);
        assertThat(ready(resumed)).hasSize(2);
        assertThat(modeling.usingDataSource(req.dataSource())).isEmpty();
    }

    @Test
    void concurrentStartAndInterruptedWriteRemainIdempotent() throws Exception {
        String sam = token("sam");
        var pool = warehouse("p1_restart");
        var req = request(sam, "p1_restart", true);
        var startGate = new CountDownLatch(1);
        String id;
        try (var threads = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<String> submit =
                    () -> {
                        startGate.await();
                        return start(sam, req).id();
                    };
            var first = threads.submit(submit);
            var second = threads.submit(submit);
            startGate.countDown();
            id = first.get(20, TimeUnit.SECONDS);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(id);
        }
        var ready = await(sam, id, State.READY);
        var keys = ready(ready);
        var choose = new ApplyPlan(ready.signature(), keys);
        pool.pause = true;
        try {
            invoke(sam, id, "apply", choose);
            assertThat(pool.started.await(15, TimeUnit.SECONDS)).isTrue();
            invoke(sam, id, "cancel", Map.of());
        } finally {
            pool.pause = false;
            pool.release.countDown();
        }
        var cancelled = await(sam, id, State.CANCELLED);
        assertThat(cancelled.results()).isEmpty();
        assertThat(modeling.usingDataSource(req.dataSource())).isEmpty();
        invoke(sam, id, "resume", Map.of());
        var complete = await(sam, id, State.COMPLETED);
        assertThat(complete.results()).hasSize(keys.size());
        assertThat(modeling.usingDataSource(req.dataSource())).hasSize(keys.size());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
            named = "BI_P1_PG_PORT",
            matches = "[0-9]{4,5}")
    void postgresBatchPersistsTwoDraftsAndMatchesIndependentControls() throws Exception {
        var connect =
                new DriverManagerDataSource(
                        "jdbc:postgresql://127.0.0.1:"
                                + Integer.parseInt(System.getenv("BI_P1_PG_PORT"))
                                + "/p1_model_eval",
                        "p2_eval",
                        System.getenv("BI_P1_PG_PASSWORD"));
        var admin = token("ada");
        var key = "p1_postgres";
        sources.registerBuiltIn(
                new DataSourceService.BuiltIn(key, "多表实测", "", DataSourceType.POSTGRESQL, connect));
        sources.test("*", key);
        sources.sync("*", key);
        var plan = await(admin, start(admin, request(admin, key, true)).id(), State.READY);
        var ids = ready(plan);
        assertThat(ids).as("%s", plan.candidates()).hasSize(2);
        invoke(admin, plan.id(), "apply", new ApplyPlan(plan.signature(), ids));
        assertThat(await(admin, plan.id(), State.COMPLETED).results()).hasSize(2);
        var drafts = modeling.usingDataSource(key);
        assertThat(drafts).hasSize(2);
        var jdbc = new JdbcTemplate(connect);
        for (var draft : drafts) {
            var spec = draft.draft();
            var amount =
                    spec.metrics().stream()
                            .filter(m ->
                                    m.aggregation().function()
                                            == io.staffos.semantic.model.Enums.AggFunction.SUM)
                            .findFirst()
                            .orElseThrow();
            boolean orders = spec.base().table().equals("fct_line");
            if (orders) {
                assertThat(spec.joins()).hasSize(1);
                assertThat(spec.joins().getFirst().keys()).hasSize(2);
            } else {
                assertThat(spec.base().table()).isEqualTo("p1_refunds");
                assertThat(spec.joins()).isEmpty();
            }
            modeling.publish("t1", "ada", draft.key(), draft.version());
            var q =
                    new SemanticQuery(
                            SemanticQuery.VERSION,
                            draft.key(),
                            List.of(SemanticQuery.MetricRef.of(amount.key())),
                            List.of(),
                            List.of(),
                            null,
                            null,
                            new TimeSpec(
                                    null,
                                    null,
                                    TimeSpec.TimeRange.relative("last_week", null),
                                    List.of(),
                                    null,
                                    null),
                            List.of(),
                            null,
                            null);
            var result = queries.execute(q, DemoModel.admin("ada"));
            var value =
                    new java.math.BigDecimal(result.rows().getFirst().get(amount.key()).toString());
            var reference =
                    jdbc.queryForObject(
                            orders
                                    ? "SELECT SUM(order_amount) FROM fct_line"
                                    : "SELECT SUM(refund_amount) FROM p1_refunds",
                            java.math.BigDecimal.class);
            assertThat(value).isEqualByComparingTo(reference);
        }
    }

    @Test
    void demoSubsetDoesNotAddUnselectedSources() throws Exception {
        String sam = token("sam");
        var directory = catalog(sam, "warehouse");
        var tables =
                directory.tables().stream()
                        .filter(s ->
                                s.endsWith("fct_traffic_di")
                                        || s.endsWith("fct_inventory_di")
                                        || s.endsWith("dim_region"))
                        .toList();
        assertThat(tables).hasSize(3);
        var request =
                new StartPlan(
                        "p1_demo_request",
                        "warehouse",
                        "trade",
                        directory.revision(),
                        tables,
                        false,
                        List.of(),
                        List.of(),
                        60);
        var plan = await(sam, start(sam, request).id(), State.READY);
        assertThat(ready(plan)).as("%s", plan.candidates()).hasSize(2);
        assertThat(plan.candidates())
                .extracting(PlanCandidate::table)
                .containsExactlyInAnyOrderElementsOf(tables);
        var inventory =
                plan.candidates().stream()
                        .filter(c -> c.table().endsWith("fct_inventory_di"))
                        .findFirst()
                        .orElseThrow();
        assertThat(inventory.warnings()).anyMatch(w -> w.contains("行权限"));
        invoke(sam, plan.id(), "apply", new ApplyPlan(plan.signature(), List.of(inventory.key())));
        await(sam, plan.id(), State.PARTIAL);
        var draft = modeling.get("t1", inventory.key());
        modeling.save("t1", "sam", inventory.key(), draft.draft(), draft.version());
        assertThat(modeling.validate("t1", inventory.key(), null).issues())
                .anyMatch(i -> i.blocking() && i.message().contains("行权限"));
        var again =
                new StartPlan(
                        "p1_demo_new_analysis",
                        "warehouse",
                        "trade",
                        directory.revision(),
                        tables,
                        false,
                        List.of(),
                        List.of(),
                        60);
        assertThat(ready(await(sam, start(sam, again).id(), State.READY)))
                .doesNotContain(inventory.key());
    }
}

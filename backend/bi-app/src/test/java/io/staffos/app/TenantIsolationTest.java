package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.app.store.SharedSemantics;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 两个租户的同名角色。一方发布的数据集、维度和指标，另一方（含管理员）在任何入口都看不到、查不到、改不了。 */
@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:tenantIsolation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
            "bi.monitoring.token=test-only-collector-never-used-outside-this-test",
            "bi.monitoring.token-file=",
            "bi.monitoring.source="
        })
class TenantIsolationTest extends IsolatedApiTestSupport {
    private static final String DATASET = "iso_visits";
    private static final String METRIC = "iso_views";
    private static final String NAME = "隔离浏览量";
    private static final String QUERY =
            "{'version':'semq/v1','metrics':['iso_views'],'time':{'range':{'relative':'last_week'}}}";
    private static final List<String> SECRETS = List.of(DATASET, METRIC, NAME, "隔离流量");

    private static final String COLLECTOR = "test-only-collector-never-used-outside-this-test";
    private static final String SCRAPE = "/actuator/prometheus";

    @Autowired ApplicationContext context;
    @Autowired MeterRegistry meters;
    @Autowired JsonMapper mapper;
    @Autowired SharedSemantics semantics;
    @Autowired JdbcClient jdbc;
    @Autowired Clock clock;

    @Value("${bi.security.jwt-secret}")
    String secret;

    private String sign(String tenant, String user, List<String> roles, int clearance) {
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        Instant now = Instant.now();
        var claims =
                JwtClaimsSet.builder()
                        .subject(user)
                        .issuedAt(now)
                        .expiresAt(now.plus(Duration.ofHours(1)))
                        .claim("tenant", tenant)
                        .claim("workspace", "w1")
                        .claim("roles", roles)
                        .claim("attrs", Map.of("area", List.of("华东", "华南", "华北")))
                        .claim("clearance", clearance)
                        .build();
        return NimbusJwtEncoder.withSecretKey(key)
                .build()
                .encode(
                        JwtEncoderParameters.from(
                                JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private String owner() {
        return sign("t1", "sam", List.of("analyst", "data_steward", "sql_explorer"), 2);
    }

    /** 与发布方同名的管理员、数据管理员和分析员，只有租户不同。 */
    private Map<String, String> outsiders() {
        return Map.of(
                "admin", sign("t2", "ada", List.of("admin"), 3),
                "steward", sign("t2", "sam", List.of("analyst", "data_steward", "sql_explorer"), 2),
                "analyst", sign("t2", "alice", List.of("analyst"), 1));
    }

    private String create(String token, String key, String name) throws Exception {
        return body(
                json(
                        post("/api/v1/datasets"),
                        token,
                        q(
                                "{'key':'"
                                        + key
                                        + "','name':'"
                                        + name
                                        + "','domain':'trade','dataSource':'warehouse','table':'fct_traffic_di'}")));
    }

    private String withMetric(String view, String key, String name) {
        var draft = (ObjectNode) mapper.readTree(view).get("draft").deepCopy();
        draft.putArray("metrics")
                .add(
                        mapper.readTree(
                                q(
                                        "{'key':'"
                                                + key
                                                + "','name':'"
                                                + name
                                                + "','synonyms':[],'description':'','aggregation':{'function':'SUM','field':'page_view'},"
                                                + "'filters':[],'additivity':'ADDITIVE','unit':'次','format':'number','polarity':'HIGHER_BETTER'}")));
        return mapper.writeValueAsString(draft);
    }

    @BeforeEach
    void publish() throws Exception {
        if (semantics.current().dataset(DATASET).isPresent()) {
            return;
        }
        String path = "/api/v1/datasets/" + DATASET;
        String draft = withMetric(create(owner(), DATASET, "隔离流量"), METRIC, NAME);
        mvc.perform(json(put(path + "?version=0"), owner(), draft)).andExpect(status().isOk());
        mvc.perform(as(post(path + "/publish?version=1"), owner())).andExpect(status().isOk());
    }

    @Test
    void onlyInternalCollectorCanScrape() throws Exception {
        mvc.perform(get(SCRAPE)).andExpect(status().isUnauthorized());
        for (String invalid :
                List.of(
                        token("alice"),
                        token("ada"),
                        owner(),
                        outsiders().get("admin"),
                        COLLECTOR + "x")) {
            mvc.perform(as(get(SCRAPE), invalid)).andExpect(status().isUnauthorized());
        }
        mvc.perform(
                        as(get(SCRAPE), COLLECTOR)
                                .with(request -> {
                                    request.setRemoteAddr("192.0.2.3");
                                    return request;
                                })
                                .header("X-Forwarded-For", "127.0.0.1"))
                .andExpect(status().isUnauthorized());
        mvc.perform(as(get(SCRAPE), COLLECTOR).header("Authorization", "Bearer " + COLLECTOR))
                .andExpect(status().isUnauthorized());
        mvc.perform(as(get("/api/v1/semantic/catalog"), COLLECTOR))
                .andExpect(status().isUnauthorized());
        mvc.perform(
                        as(get(SCRAPE), COLLECTOR)
                                .with(request -> {
                                    request.setRemoteAddr("::1");
                                    return request;
                                }))
                .andExpect(status().isOk());
    }

    @Test
    void scrapeOmitsBothTenantsContentAndPhysicalIdentifiers() throws Exception {
        for (String tenant : List.of("t1", "t2")) {
            var user = sign(tenant, "monitoring-canary-" + tenant, List.of("admin"), 3);
            mvc.perform(
                            json(
                                    post("/api/v1/sessions"),
                                    user,
                                    q("{'title':'private-title-" + tenant + "'}")))
                    .andExpect(status().isOk());
            meters.counter(
                            "bi.scrape.guard",
                            "tenant",
                            tenant,
                            "question",
                            "private-title-" + tenant,
                            "result",
                            "ok")
                    .increment();
            meters.counter("http.client.requests", "client.name", "private-host-" + tenant)
                    .increment();
        }
        mvc.perform(json(post("/api/v1/query"), owner(), q(QUERY))).andExpect(status().isOk());
        meters.counter("hikaricp.synthetic", "pool", "ds-private-pool").increment();
        meters.counter("disk.synthetic", "path", "private-directory").increment();
        String scrape = body(as(get(SCRAPE), COLLECTOR));
        assertThat(scrape)
                .contains("bi_scrape_guard_total", "bi_query_seconds_count", "result=\"ok\"")
                .doesNotContain(SECRETS)
                .doesNotContain(
                        "monitoring-canary-",
                        "private-title-",
                        "private-host-",
                        "private-directory",
                        "private-pool",
                        "SecurityConfig$$Lambda",
                        "tenant=",
                        "dataSource=",
                        "datasets=",
                        "warehouse",
                        "fingerprint=",
                        "fct_traffic_di",
                        COLLECTOR,
                        secret);
    }

    @Test
    void readinessStopsNewRequestsWithoutFailingLivenessOrMonitoring() throws Exception {
        var requestToken = token("sam");
        try {
            AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
            mvc.perform(get("/actuator/health/readiness"))
                    .andExpect(status().isServiceUnavailable());
            mvc.perform(as(get("/api/v1/semantic/catalog"), requestToken))
                    .andExpect(status().isServiceUnavailable());
            mvc.perform(as(get(SCRAPE), COLLECTOR)).andExpect(status().isOk());
            assertThat(body(get("/actuator/health/liveness")))
                    .contains("\"UP\"")
                    .doesNotContain("components", "details");
            mvc.perform(get("/actuator/health")).andExpect(status().isServiceUnavailable());
        } finally {
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
        }
        assertThat(body(get("/actuator/health")))
                .contains("\"UP\"")
                .doesNotContain("components", "details");
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/semantic/catalog"), requestToken)).andExpect(status().isOk());
    }

    private void hides(String who, MockHttpServletRequestBuilder request) throws Exception {
        assertThat(body(request)).as(who).doesNotContain(SECRETS);
    }

    /** 每个目录类入口：发布方能看到，另一租户看不到。 */
    @Test
    void listsShowOnlyTheTenantsOwnObjects() throws Exception {
        List<String> shown =
                List.of(
                        "/api/v1/semantic/catalog",
                        "/api/v1/semantic/search?q=" + NAME,
                        "/api/v1/metrics",
                        "/api/v1/analysis/fields",
                        "/api/v1/freshness/datasets",
                        "/api/v1/semantic/discover?q=" + NAME);
        for (String path : shown) {
            assertThat(body(as(get(path), owner()))).as(path).containsAnyOf(METRIC, DATASET);
            for (var o : outsiders().entrySet()) {
                hides(o.getKey() + " " + path, as(get(path), o.getValue()));
            }
        }
        List<String> steward =
                List.of(
                        "/api/v1/datasets",
                        "/api/v1/datasets/options",
                        "/api/v1/metrics/atomics/options",
                        "/api/v1/datasources/warehouse/usage");
        for (String path : steward) {
            assertThat(body(as(get(path), owner()))).as(path).containsAnyOf(METRIC, DATASET);
            for (String who : List.of("admin", "steward")) {
                hides(who + " " + path, as(get(path), outsiders().get(who)));
            }
        }
        String ours = sign("t1", "ada", List.of("admin"), 3);
        String permissions = "/api/v1/permissions/datasets";
        assertThat(body(as(get(permissions), ours))).contains(DATASET);
        hides("permissions", as(get(permissions), outsiders().get("admin")));
    }

    @Test
    void nothingComputesAnotherTenantsMetric() throws Exception {
        mvc.perform(json(post("/api/v1/query"), owner(), q(QUERY))).andExpect(status().isOk());
        Map<String, String> requests =
                Map.of(
                        "/api/v1/query",
                        QUERY,
                        "/api/v1/query/explain",
                        QUERY,
                        "/api/v1/analysis/run",
                        "{'metrics':['iso_views'],'rows':[],'limit':100}",
                        "/api/v1/analysis/series",
                        "{'metric':'iso_views','grain':'day','history':28,'horizon':4,'filters':[]}",
                        "/api/v1/dashboards/widgets/preview",
                        "{'id':'w1','kind':'kpi','query':" + QUERY + "}",
                        "/api/v1/schedules",
                        "{'name':'越权周报','skill':'weekly-business-report','cron':'0 0 9 * * MON',"
                            + "'variables':{'metrics':['iso_views']},'recipients':['ops@example.org']}",
                        "/api/v1/monitor/alerts/try",
                        "{'name':'x','spec':{'metric':'iso_views','grain':'day','condition':"
                            + "{'compare':'wow','direction':'down','threshold':0.05},'recipients':['ada']}}");
        for (var r : requests.entrySet()) {
            for (var o : outsiders().entrySet()) {
                var response =
                        mvc.perform(json(post(r.getKey()), o.getValue(), q(r.getValue())))
                                .andReturn()
                                .getResponse();
                assertThat(response.getStatus())
                        .as(o.getKey() + " " + r.getKey())
                        .isBetween(400, 499);
                assertThat(response.getContentAsString()).doesNotContain(DATASET, NAME);
            }
        }
        List<String> missing =
                List.of(
                        "/api/v1/metrics/" + METRIC,
                        "/api/v1/metrics/" + METRIC + "/trend",
                        "/api/v1/metrics/" + METRIC + "/graph",
                        "/api/v1/semantic/metrics/" + METRIC,
                        "/api/v1/freshness/datasets/" + DATASET);
        for (String path : missing) {
            for (String token : outsiders().values()) {
                mvc.perform(as(get(path), token)).andExpect(status().isNotFound());
            }
        }
    }

    @Test
    void questionsAndMcpDoNotRevealIt() throws Exception {
        assertThat(ask(owner(), "上周的" + NAME)).contains(METRIC);
        for (var o : outsiders().entrySet()) {
            assertThat(ask(o.getValue(), "上周的" + NAME))
                    .as(o.getKey())
                    .doesNotContain(METRIC, DATASET);
            assertThat(ask(o.getValue(), "上周的浏览量")).as(o.getKey()).doesNotContain(SECRETS);
            String call =
                    mapper.writeValueAsString(
                            Map.of(
                                    "jsonrpc",
                                    "2.0",
                                    "id",
                                    1,
                                    "method",
                                    "tools/call",
                                    "params",
                                    Map.of("name", "metric_catalog", "arguments", Map.of())));
            hides("mcp " + o.getKey(), json(post("/api/v1/mcp"), o.getValue(), call));
        }
    }

    /** 点选数据集时直接提交标识，也不能借此使用或确认另一租户的数据集。 */
    @Test
    void anotherTenantsDatasetCannotBeChosen() throws Exception {
        for (var o : outsiders().entrySet()) {
            String sid =
                    JsonPath.read(
                            body(json(post("/api/v1/sessions"), o.getValue(), q("{'title':'问数'}"))),
                            "$.id");
            String reply =
                    mvc.perform(
                                    json(
                                            post("/api/v1/sessions/" + sid + "/messages"),
                                            o.getValue(),
                                            q(
                                                    "{'text':'上周的浏览量','choice':{'kind':'dataset','text':'上周的浏览量','value':'"
                                                            + DATASET
                                                            + "','label':'x'}}")))
                            .andExpect(status().isBadRequest())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            assertThat(reply).as(o.getKey()).doesNotContain(NAME, METRIC, "隔离流量");
        }
    }

    private String ask(String token, String question) throws Exception {
        String sid =
                JsonPath.read(
                        body(json(post("/api/v1/sessions"), token, q("{'title':'问数'}"))), "$.id");
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                token,
                                mapper.writeValueAsString(Map.of("text", question))))
                .andExpect(status().isAccepted());
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            String history = body(as(get("/api/v1/sessions/" + sid + "/history"), token));
            if (history.contains("turn_done")) {
                return history;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("No reply to " + question);
    }

    @Test
    void anotherStewardCannotOpenChangeOrDeleteIt() throws Exception {
        String path = "/api/v1/datasets/" + DATASET;
        for (String who : List.of("admin", "steward")) {
            String token = outsiders().get(who);
            mvc.perform(as(get(path), token)).andExpect(status().isNotFound());
            mvc.perform(as(post(path + "/publish?version=2"), token))
                    .andExpect(status().isNotFound());
            mvc.perform(as(delete(path), token)).andExpect(status().isNotFound());
            mvc.perform(
                            json(
                                    post("/api/v1/metrics/" + METRIC + "/changes"),
                                    token,
                                    q(
                                            "{'definition':{'aggregation':{'fn':'SUM','field':'page_view'},'filters':[],"
                                                + "'timeField':'dt','additivity':'ADDITIVE'},'reason':'x'}")))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void aTakenKeyIsRefusedWithoutSayingWhoHasIt() throws Exception {
        String steward = outsiders().get("steward");
        String clash = create(steward, DATASET, "撞名");
        assertThat(clash).contains("已被使用").doesNotContain("隔离流量", "t1", NAME);
        String view = create(steward, "iso_other", "另一份流量");
        String draft = withMetric(view, METRIC, "另一个浏览量");
        String checked = body(json(post("/api/v1/datasets/iso_other/validate"), steward, draft));
        assertThat(checked).contains("已被占用").doesNotContain("隔离流量", NAME);
        body(as(delete("/api/v1/datasets/iso_other"), steward));
    }

    @Test
    void aChangeToASharedMetricIsReviewedInItsTenant() throws Exception {
        String change =
                q(
                        "{'definition':{'aggregation':{'fn':'SUM','field':'refund_amount'},"
                            + "'filters':[{'field':'is_test_account','op':'eq','values':[0]},"
                            + "{'field':'channel','op':'ne','values':['直播']}],"
                            + "'timeField':'dt','additivity':'ADDITIVE'},'reason':'只在本租户可见的原因'}");
        String path = "/api/v1/metrics/refund_amount";
        mvc.perform(json(post(path + "/changes"), owner(), change)).andExpect(status().isCreated());
        mvc.perform(as(post(path + "/changes/2/submit"), owner())).andExpect(status().isOk());
        String reviews = "/api/v1/metrics/reviews";
        assertThat(body(as(get(reviews), owner()))).contains("只在本租户可见的原因");
        for (String who : List.of("admin", "steward")) {
            String token = outsiders().get(who);
            assertThat(body(as(get(reviews), token))).doesNotContain("refund_amount");
            assertThat(body(as(get(path), token))).doesNotContain("只在本租户可见的原因");
            mvc.perform(as(post(path + "/changes/2/approve"), token))
                    .andExpect(status().isNotFound());
            mvc.perform(as(post(path + "/changes/2/withdraw"), token))
                    .andExpect(status().isNotFound());
            assertThat(body(json(post(path + "/changes"), token, change)))
                    .contains("正由其他租户修改")
                    .doesNotContain("sam");
        }
        mvc.perform(as(post(path + "/changes/2/withdraw"), owner())).andExpect(status().isOk());
        mvc.perform(as(delete(path + "/changes/2"), owner())).andExpect(status().is2xxSuccessful());
    }

    /** 升级前的快照没有归属：按发布记录补全，来源不明的对象不向任何租户开放。 */
    @Test
    void snapshotsFromBeforeOwnersAreAssigned() {
        SemanticModel base = DemoModel.load(LocalDate.now(clock));
        String saved =
                jdbc.sql("SELECT payload FROM semantic_snapshot WHERE id=1")
                        .query(String.class)
                        .single();
        var old = (ObjectNode) mapper.readTree(saved);
        old.remove("owners");
        var orphan = (ObjectNode) mapper.readTree(saved).path("datasets").get(0).deepCopy();
        orphan.put("key", "iso_lost");
        ((tools.jackson.databind.node.ArrayNode) old.path("datasets")).add(orphan);
        try {
            jdbc.sql("UPDATE semantic_snapshot SET payload=? WHERE id=1")
                    .param(mapper.writeValueAsString(old))
                    .update();
            var upgraded = new SharedSemantics(base, jdbc, mapper);
            upgraded.start();
            SemanticModel all = upgraded.current();
            assertThat(all.owner(Owned.DATASET, DATASET)).contains("t1");
            assertThat(all.owner(Owned.METRIC, METRIC)).contains("t1");
            assertThat(all.owner(Owned.METRIC, "gmv")).isEmpty();
            assertThat(all.dataset("iso_lost")).isPresent();
            assertThat(upgraded.forTenant("t1").metric(METRIC)).isPresent();
            assertThat(upgraded.forTenant("t2").metric(METRIC)).isEmpty();
            for (String tenant : List.of("t1", "t2")) {
                assertThat(upgraded.forTenant(tenant).dataset("iso_lost")).isEmpty();
                assertThat(upgraded.forTenant(tenant).metric("gmv")).isPresent();
            }
        } finally {
            jdbc.sql("UPDATE semantic_snapshot SET payload=? WHERE id=1").param(saved).update();
        }
    }

    /** 指定维护方后，其他租户的数据管理员不能改动共用指标。 */
    @Test
    void sharedObjectsCanBeLimitedToOneTenant() {
        var limited = new SharedSemantics(semantics.current(), jdbc, mapper, "t1");
        assertThat(limited.mayEditShared("t1")).isTrue();
        assertThat(limited.mayEditShared("t2")).isFalse();
        assertThat(semantics.mayEditShared("t2")).as("默认不限制").isTrue();
    }
}

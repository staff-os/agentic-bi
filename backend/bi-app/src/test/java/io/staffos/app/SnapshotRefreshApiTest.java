package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.staffos.app.jobs.SnapshotRefreshJob;
import io.staffos.app.store.SnapshotRefresh;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.datasource.DataSourceService;
import io.staffos.freshness.FreshnessStore;
import io.staffos.modeling.DatasetSpec;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 外部快照的定时刷新。外部服务为回环地址上的替身，通过改写上次刷新时间使来源到期。 */
@ExtendWith(OutputCaptureExtension.class)
class SnapshotRefreshApiTest extends IsolatedApiTestSupport {
    private static final String BASE = "/api/v1/datasources/";
    private static final String SECRET = "ephemeral-token";
    private static final Scope TINA = scope("t2", "tina", Scope.DATA_STEWARD);

    /** 键为请求路径，也是数据源标识。值为空时返回 500。 */
    private static final Map<String, String> RESPONSES = new ConcurrentHashMap<>();

    private static final Map<String, AtomicInteger> CALLS = new ConcurrentHashMap<>();
    private static HttpServer endpoint;

    @Autowired SnapshotRefreshJob job;
    @Autowired SnapshotRefresh refresh;
    @Autowired DataSourceService sources;
    @Autowired FreshnessStore freshness;
    @Autowired UserDirectory users;
    @Autowired InboxStore inbox;
    @Autowired LockProvider locks;
    @Autowired JdbcClient jdbc;
    @Autowired JsonMapper mapper;
    @Autowired Clock clock;

    @DynamicPropertySource
    static void localSources(DynamicPropertyRegistry config) throws IOException {
        config.add(
                "spring.datasource.url",
                () ->
                        "jdbc:h2:mem:snapshots;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH");
        endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext(
                "/",
                exchange -> {
                    try (exchange) {
                        String key = exchange.getRequestURI().getPath().substring(1);
                        CALLS.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
                        String page = key + "?" + exchange.getRequestURI().getRawQuery();
                        var body =
                                RESPONSES
                                        .getOrDefault(page, RESPONSES.getOrDefault(key, ""))
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(
                                body.length == 0 ? 500 : 200, Math.max(body.length, -1));
                        exchange.getResponseBody().write(body);
                    }
                });
        endpoint.start();
        source(config, 0, "t1", "stock", "PT1H");
        source(config, 1, "t1", "manual", "");
        source(config, 2, "t1", "unused", "PT1H");
        source(config, 3, "t2", "other", "PT1H");
        // 误把其他租户的标识配置给本租户时，不得读写对方的快照
        source(config, 4, "t1", "other", "PT1H");
        source(config, 5, "t1", "paged", "PT1H");
        config.add("bi.enterprise.sources[5].paging.mode", () -> "page");
    }

    private static void source(
            DynamicPropertyRegistry config, int i, String tenant, String key, String every) {
        String prefix = "bi.enterprise.sources[" + i + "].";
        String url = "http://127.0.0.1:" + endpoint.getAddress().getPort() + "/" + key;
        config.add(prefix + "tenant", () -> tenant);
        config.add(prefix + "key", () -> key);
        config.add(prefix + "name", () -> "库存" + key);
        config.add(prefix + "type", () -> "API");
        config.add(prefix + "url", () -> url);
        config.add(prefix + "password", () -> SECRET);
        if (!every.isEmpty()) {
            config.add(prefix + "refresh", () -> every);
        }
    }

    @AfterAll
    static void stop() {
        if (endpoint != null) {
            endpoint.stop(0);
        }
    }

    @BeforeEach
    void start() {
        CALLS.clear();
        List.of("stock", "manual", "unused", "other").forEach(k -> respond(k, 17));
        users.record(new UserProfile(TINA, "数据管理员", "tina@example.com", Instant.now()));
        users.record(
                new UserProfile(
                        scope("t2", "tom", "analyst"), "分析师", "tom@example.com", Instant.now()));
    }

    @AfterEach
    void clean() {
        for (String key : List.of("stock", "manual", "other", "paged")) {
            jdbc.sql("DELETE FROM data_source WHERE ds_key=?").param(key).update();
        }
        jdbc.sql("DELETE FROM inbox_message").update();
    }

    @Test
    void refreshesOnlyImportedAndDueSnapshots() throws Exception {
        String sam = token("sam");
        pull(sam, "stock", 0);
        pull(sam, "manual", 0);
        assertThat(refreshView(sam, "manual")).containsEntry("everySeconds", 0);
        assertThat(refreshView(sam, "stock"))
                .containsEntry("everySeconds", 3600)
                .containsEntry("automatic", false)
                .containsEntry("ok", true);
        respond("stock", 38);
        respond("manual", 38);
        CALLS.clear();
        String catalog = body(as(get("/api/v1/datasources?type=API"), sam));
        assertThat(JsonPath.<List<String>>read(catalog, "$[*].syncState"))
                .containsExactly("IDLE", "IDLE");
        assertThat(CALLS).isEmpty();

        job.tick();
        assertThat(CALLS).isEmpty();

        expire("stock");
        expire("manual");
        long cached = freshness.version("stock");
        job.tick();
        assertThat(CALLS).containsOnlyKeys("stock");
        assertThat(preview(sam, "stock")).contains("38");
        assertThat(preview(sam, "manual")).contains("17").doesNotContain("38");
        assertThat(freshness.version("stock")).isGreaterThan(cached);
        assertThat(refreshView(sam, "stock"))
                .containsEntry("automatic", true)
                .containsEntry("ok", true)
                .containsEntry("failures", 0);
        assertThat(sources.get("t1", "stock").updatedBy()).isEqualTo("snapshot-refresh");
        assertThat(sources.list("t1")).noneMatch(s -> s.key().equals("unused"));
        assertThat(body(as(get(BASE + "stock/activity"), sam))).contains("snapshot-refresh");
        assertThat(messages("t1", "sam")).isEmpty();
    }

    @Test
    void snapshotsImportedBeforeTheUpgradeBecomeDue() throws Exception {
        String sam = token("sam");
        pull(sam, "stock", 0);
        jdbc.sql("DELETE FROM snapshot_refresh").update();
        assertThat(refreshView(sam, "stock")).containsEntry("lastAt", null);
        job.tick();
        assertThat(CALLS.get("stock")).hasValue(1);
        jdbc.sql("UPDATE data_source SET updated_at=? WHERE ds_key='stock'")
                .param(Timestamp.from(clock.instant().minus(Duration.ofHours(2))))
                .update();
        job.tick();
        assertThat(CALLS.get("stock")).hasValue(2);
        assertThat(refreshView(sam, "stock")).containsEntry("ok", true);
    }

    @Test
    void datasetsOnTheSnapshotAreProbedAfterARefresh() throws Exception {
        String sam = token("sam");
        RESPONSES.put("stock", "[{\"day\":\"2026-12-01\",\"amount\":17}]");
        pull(sam, "stock", 0);
        String created =
                body(
                        json(
                                post("/api/v1/datasets"),
                                sam,
                                q(
                                        "{'key':'stock_model','name':'库存','domain':'trade','dataSource':'stock','table':'uploaded_data'}")));
        var draft =
                mapper.readValue(
                        mapper.writeValueAsString(JsonPath.read(created, "$.draft")),
                        DatasetSpec.class);
        body(
                json(
                        put("/api/v1/datasets/stock_model?version=0"),
                        sam,
                        mapper.writeValueAsString(draft)));
        mvc.perform(as(post("/api/v1/datasets/stock_model/publish?version=1"), sam))
                .andExpect(status().isOk());
        body(as(post("/api/v1/freshness/datasets/stock_model/check"), sam));
        RESPONSES.put("stock", "[{\"day\":\"2026-12-02\",\"amount\":18}]");
        expire("stock");
        job.tick();
        String seen = body(as(get("/api/v1/freshness/datasets/stock_model"), sam));
        assertThat(JsonPath.<String>read(seen, "$.latest")).isEqualTo("2026-12-02");
        assertThat(JsonPath.<String>read(seen, "$.notifiedAt")).isNotBlank();
    }

    @Test
    void failuresKeepTheSnapshotAndNotifyStewardsOncePerStreak(CapturedOutput output)
            throws Exception {
        String sam = token("sam");
        pull(sam, "stock", 0);
        RESPONSES.put("stock", "");
        long version = sources.get("t1", "stock").version();
        for (int i = 1; i <= 3; i++) {
            expire("stock");
            job.tick();
            assertThat(refreshView(sam, "stock"))
                    .containsEntry("ok", false)
                    .containsEntry("automatic", true)
                    .containsEntry("failures", i);
        }
        assertThat(preview(sam, "stock")).contains("17");
        assertThat(sources.get("t1", "stock").version()).isEqualTo(version);
        assertThat(messages("t1", "sam")).hasSize(1);
        assertThat(messages("t1", "alice")).isEmpty();
        assertThat(messages("t1", "ada")).isEmpty();
        assertThat(messages("t2", "tina")).isEmpty();

        String visible =
                body(as(get(BASE + "stock"), sam)) + messages("t1", "sam") + output.getAll();
        assertThat(visible)
                .contains("无法读取外部数据")
                .doesNotContain(SECRET, "127.0.0.1:" + endpoint.getAddress().getPort());

        respond("stock", 20);
        expire("stock");
        job.tick();
        assertThat(refreshView(sam, "stock"))
                .containsEntry("ok", true)
                .containsEntry("message", null)
                .containsEntry("failures", 0);
        RESPONSES.put("stock", "");
        expire("stock");
        job.tick();
        assertThat(messages("t1", "sam")).hasSize(2);
    }

    @Test
    void aFailedPageKeepsTheWholeSnapshot() throws Exception {
        String sam = token("sam");
        RESPONSES.put("paged?page=1", "[{\"amount\":17}]");
        RESPONSES.put("paged?page=2", "[{\"amount\":18}]");
        RESPONSES.put("paged?page=3", "[]");
        pull(sam, "paged", 0);
        assertThat(preview(sam, "paged")).contains("17", "18");
        long version = sources.get("t1", "paged").version();

        RESPONSES.put("paged?page=1", "[{\"amount\":38}]");
        RESPONSES.put("paged?page=2", "");
        expire("paged");
        job.tick();
        assertThat(refreshView(sam, "paged")).containsEntry("ok", false);
        assertThat(preview(sam, "paged")).contains("17", "18").doesNotContain("38");
        assertThat(sources.get("t1", "paged").version()).isEqualTo(version);
    }

    @Test
    void changedColumnsAndInvalidContentAreReportedWithoutDetails() throws Exception {
        String sam = token("sam");
        pull(sam, "stock", 0);
        var cases =
                Map.of(
                        "[{\"SUM(secret_amount)\":1}]", "列名、顺序或数据类型",
                        "[{\"amount\":\"文本\"}]", "列名、顺序或数据类型",
                        "[]", "返回的数据为空",
                        "<html>amount</html>", "返回的数据为空",
                        "[{\"amount\":{}}]", "返回的数据为空");
        for (var c : cases.entrySet()) {
            RESPONSES.put("stock", c.getKey());
            expire("stock");
            job.tick();
            assertThat((String) refreshView(sam, "stock").get("message"))
                    .contains(c.getValue())
                    .doesNotContain("SUM", "amount");
            assertThat(preview(sam, "stock")).contains("17");
        }
        assertThat(messages("t1", "sam")).hasSize(1);

        // 部署配置改为另一种来源时不再访问外部服务
        jdbc.sql("UPDATE file_source SET connector='HIVE' WHERE ds_key='stock'").update();
        CALLS.clear();
        expire("stock");
        job.tick();
        assertThat(CALLS).isEmpty();
        assertThat((String) refreshView(sam, "stock").get("message")).contains("部署配置");
    }

    @Test
    void manualFailuresAreRecordedButNotSentToTheInbox() throws Exception {
        String sam = token("sam");
        pull(sam, "stock", 0);
        RESPONSES.put("stock", "");
        mvc.perform(as(post(BASE + "stock/snapshot?version=1"), sam))
                .andExpect(status().isBadRequest());
        assertThat(refreshView(sam, "stock"))
                .containsEntry("ok", false)
                .containsEntry("automatic", false);
        assertThat(messages("t1", "sam")).isEmpty();
        expire("stock");
        job.tick();
        assertThat(messages("t1", "sam")).hasSize(1);
    }

    @Test
    void eachTenantOnlyRefreshesAndHearsAboutItsOwnSnapshots() throws Exception {
        String sam = token("sam");
        refresh.pull(TINA, "other", 0, false);
        pull(sam, "stock", 0);
        CALLS.clear();
        respond("other", 38);
        expire("other");
        job.tick();
        // 两个租户都配置了 other，只有拥有该快照的 t2 执行
        assertThat(CALLS).containsOnlyKeys("other");
        assertThat(CALLS.get("other")).hasValue(1);
        assertThat(sources.get("t2", "other").tenant()).isEqualTo("t2");
        var before = refresh.view("t2", sources.get("t2", "other"));
        assertThat(before.ok()).isTrue();

        RESPONSES.put("other", "");
        mvc.perform(as(post(BASE + "other/snapshot?version=2"), sam))
                .andExpect(status().isBadRequest());
        assertThat(refresh.view("t2", sources.get("t2", "other"))).isEqualTo(before);

        expire("other");
        job.tick();
        assertThat(messages("t2", "tina")).hasSize(1);
        assertThat(messages("t2", "tom")).isEmpty();
        assertThat(messages("t1", "sam")).isEmpty();
        mvc.perform(as(get(BASE + "other"), sam)).andExpect(status().isNotFound());
    }

    @Test
    void anotherInstanceHoldingTheLockSkipsTheRound() throws Exception {
        pull(token("sam"), "stock", 0);
        expire("stock");
        CALLS.clear();
        var held =
                locks.lock(
                                new LockConfiguration(
                                        Instant.now(),
                                        "snapshot-refresh",
                                        Duration.ofMinutes(5),
                                        Duration.ZERO))
                        .orElseThrow();
        try {
            job.tick();
            assertThat(CALLS).isEmpty();
        } finally {
            held.unlock();
        }
        job.tick();
        job.tick();
        assertThat(CALLS.get("stock")).hasValue(1);
    }

    private void pull(String token, String key, long version) throws Exception {
        mvc.perform(as(post(BASE + key + "/snapshot?version=" + version), token))
                .andExpect(status().isOk());
    }

    private Map<String, Object> refreshView(String token, String key) throws Exception {
        return JsonPath.read(body(as(get(BASE + key), token)), "$.refresh");
    }

    private String preview(String token, String key) throws Exception {
        return body(as(get(BASE + key + "/preview?schema=public&name=uploaded_data"), token));
    }

    private List<InboxMessage> messages(String tenant, String user) {
        return inbox.list(tenant, user, null, 50);
    }

    private static void respond(String key, int amount) {
        RESPONSES.put(key, "[{\"amount\":" + amount + "}]");
    }

    private void expire(String key) {
        jdbc.sql("UPDATE snapshot_refresh SET attempted_at=? WHERE ds_key=?")
                .params(Timestamp.from(clock.instant().minus(Duration.ofHours(2))), key)
                .update();
    }

    private static Scope scope(String tenant, String user, String role) {
        return new Scope(tenant, "w1", user, Set.of(role), Map.of(), 2);
    }
}

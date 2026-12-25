package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.staffos.app.store.FileSources;
import io.staffos.app.store.SnapshotRefresh;
import io.staffos.datasource.DataSourceService;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 外部快照的增量合并。外部服务为回环地址上的替身，记录收到的查询串或 SQL。 */
class MergedSnapshotApiTest extends ApiTestSupport {
    private static final String BASE = "/api/v1/datasources/";
    private static final int PAGE = 10_000;
    private static final List<String> ASKED = new CopyOnWriteArrayList<>();
    private static volatile Function<String, String> answer = q -> "[]";
    private static HttpServer endpoint;

    @Autowired SnapshotRefresh refresh;
    @Autowired DataSourceService sources;
    @Autowired FileSources files;
    @Autowired JdbcClient jdbc;
    @Autowired Clock clock;

    @DynamicPropertySource
    static void localSources(DynamicPropertyRegistry config) throws IOException {
        config.add(
                "spring.datasource.url",
                () ->
                        "jdbc:h2:mem:merged;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext(
                "/",
                exchange -> {
                    try (exchange) {
                        String sql =
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8);
                        String asked = sql.isEmpty() ? exchange.getRequestURI().getQuery() : sql;
                        ASKED.add(asked);
                        var body = answer.apply(asked).getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, body.length == 0 ? -1 : body.length);
                        exchange.getResponseBody().write(body);
                    }
                });
        endpoint.start();
        source(config, 0, "orders", "API");
        config.add("bi.enterprise.sources[0].paging.mode", () -> "PAGE");
        config.add("bi.enterprise.sources[0].merge.param", () -> "since");
        source(config, 1, "clicks", "CLICKHOUSE");
        config.add("bi.enterprise.sources[1].query", () -> "SELECT * FROM clicks");
        config.add(
                "bi.enterprise.sources[1].merge.query",
                () -> "SELECT * FROM clicks WHERE updated >= '{since}'");
    }

    private static void source(DynamicPropertyRegistry config, int i, String key, String type) {
        String prefix = "bi.enterprise.sources[" + i + "].";
        String url = "http://127.0.0.1:" + endpoint.getAddress().getPort() + "/" + key;
        config.add(prefix + "tenant", () -> "t1");
        config.add(prefix + "key", () -> key);
        config.add(prefix + "name", () -> "订单" + key);
        config.add(prefix + "type", () -> type);
        config.add(prefix + "url", () -> url);
        config.add(prefix + "refresh", () -> "PT1H");
        config.add(prefix + "merge.key", () -> "id");
        config.add(prefix + "merge.updated", () -> "updated");
    }

    @AfterAll
    static void stop() {
        endpoint.stop(0);
    }

    @AfterEach
    void clean() {
        ASKED.clear();
        jdbc.sql("DELETE FROM data_source WHERE ds_key IN ('orders','clicks')").update();
    }

    @Test
    void changesAreMergedIntoASnapshotBeyondTheFileLimit() throws Exception {
        String sam = token("sam");
        answer = q -> all(q, 45_000);
        pull(sam, false);
        assertThat(ASKED).hasSize(6).first().isEqualTo("page=1");
        assertThat(totals("orders")).containsExactly(45_000L, 45_000L);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM file_source_part").query(Integer.class).single())
                .isEqualTo(23);

        // 只取变化：改一行，加一行。只有这两行所在的块会重写
        ASKED.clear();
        jdbc.sql("UPDATE file_source_part SET payload=payload || ' ' WHERE ds_key='orders'")
                .update();
        answer =
                q ->
                        q.endsWith("page=1")
                                ? "["
                                        + row(7, 100, "2026-12-14 09:00:00")
                                        + ","
                                        + row(45_001, 5, "2026-12-14 09:00:00")
                                        + "]"
                                : "[]";
        pull(sam, false);
        assertThat(ASKED)
                .containsExactly(
                        "since=2026-12-14T07:00:00&page=1", "since=2026-12-14T07:00:00&page=2");
        assertThat(totals("orders")).containsExactly(45_001L, 45_104L);
        assertThat(
                        jdbc.sql(
                                        "SELECT COUNT(*) FROM file_source_part WHERE payload NOT"
                                                + " LIKE '% '")
                                .query(Integer.class)
                                .single())
                .isEqualTo(2);
        assertThat(merge(sam, "orders"))
                .containsEntry("rows", 45_001)
                .containsEntry("changed", 2)
                .containsEntry("corrected", 0);

        // 没有变化时不产生新版本
        long version = sources.get("t1", "orders").version();
        answer = q -> "[]";
        pull(sam, false);
        assertThat(sources.get("t1", "orders").version()).isEqualTo(version);
        assertThat(merge(sam, "orders")).containsEntry("changed", 0);
    }

    @Test
    void aFullCheckRunsWhenDueOrAskedForAndReportsCorrections() throws Exception {
        String sam = token("sam");
        answer = q -> all(q, 30);
        pull(sam, false);
        jdbc.sql("UPDATE snapshot_merge SET full_at=? WHERE ds_key='orders'")
                .param(Timestamp.from(clock.instant().minus(Duration.ofDays(8))))
                .update();
        ASKED.clear();
        answer = q -> all(q, 28);
        pull(sam, false);
        assertThat(ASKED).containsExactly("page=1", "page=2");
        assertThat(totals("orders")).containsExactly(28L, 28L);
        assertThat(merge(sam, "orders")).containsEntry("corrected", 2).containsEntry("rows", 28);

        ASKED.clear();
        pull(sam, true);
        assertThat(ASKED).first().isEqualTo("page=1");
        assertThat(merge(sam, "orders")).containsEntry("corrected", 0);
    }

    @Test
    void brokenChangesKeepTheSnapshot() throws Exception {
        String sam = token("sam");
        answer = q -> all(q, 30);
        pull(sam, false);
        for (String bad :
                List.of(
                        "[" + row(1, 2, "") + "," + row(1, 3, "") + "]",
                        "[{\"id\":1,\"amount\":2}]",
                        "[{\"id\":31,\"amount\":\"文本\",\"updated\":\"2026-12-14 09:00:00\"}]")) {
            answer = q -> q.endsWith("page=1") ? bad : "[]";
            mvc.perform(as(post(BASE + "orders/snapshot?version=1"), sam))
                    .andExpect(status().isBadRequest());
            assertThat(totals("orders")).containsExactly(30L, 30L);
        }
    }

    @Test
    void databaseQueriesReceiveTheStartingPoint() throws Exception {
        String sam = token("sam");
        answer = q -> row(1, 1, "2026-12-14 08:00:00") + "\n" + row(2, 1, "2026-12-14 08:00:00");
        mvc.perform(as(post(BASE + "clicks/snapshot?version=0"), sam)).andExpect(status().isOk());
        answer = q -> "";
        mvc.perform(as(post(BASE + "clicks/snapshot?version=1"), sam)).andExpect(status().isOk());
        assertThat(ASKED)
                .containsExactly(
                        "SELECT * FROM clicks FORMAT JSONEachRow",
                        "SELECT * FROM clicks WHERE updated >= '2026-12-14 07:00:00' FORMAT"
                                + " JSONEachRow");
        assertThat(totals("clicks")).containsExactly(2L, 2L);
        // 全量没有数据多半是来源异常，保留原快照
        mvc.perform(as(post(BASE + "clicks/snapshot?version=1&full=true"), sam))
                .andExpect(status().isBadRequest());
        assertThat(totals("clicks")).containsExactly(2L, 2L);
    }

    private void pull(String token, boolean full) throws Exception {
        boolean known = sources.list("t1").stream().anyMatch(s -> s.key().equals("orders"));
        long version = known ? sources.get("t1", "orders").version() : 0;
        mvc.perform(as(post(BASE + "orders/snapshot?version=" + version + "&full=" + full), token))
                .andExpect(status().isOk());
    }

    private Map<String, Object> merge(String token, String key) throws Exception {
        return JsonPath.read(body(as(get(BASE + key), token)), "$.refresh.merge");
    }

    private List<Long> totals(String key) {
        String token = sources.get("t1", key).settings().database();
        return JdbcClient.create(files.pool(token))
                .sql("SELECT COUNT(*),SUM(field_2) FROM uploaded_data")
                .query((rs, i) -> List.of(rs.getLong(1), rs.getLong(2)))
                .single();
    }

    private static String all(String query, int rows) {
        int page = Integer.parseInt(query.substring(query.lastIndexOf('=') + 1));
        return IntStream.rangeClosed((page - 1) * PAGE + 1, Math.min(page * PAGE, rows))
                .mapToObj(i -> row(i, 1, "2026-12-14 08:00:00"))
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static String row(int id, int amount, String updated) {
        return "{\"id\":%d,\"amount\":%d,\"updated\":\"%s\"}".formatted(id, amount, updated);
    }
}

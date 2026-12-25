package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.staffos.app.config.EnterpriseProperties.PageMode;
import io.staffos.app.config.EnterpriseProperties.Paging;
import io.staffos.app.config.EnterpriseProperties.Source;
import io.staffos.common.BiException;
import io.staffos.datasource.DataSourceType;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 外部接口分页。接口为回环地址上的替身，按查询串返回内容。 */
class SnapshotPagesTest {
    private static final int LIMIT = 5242880;
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private volatile Function<String, String> answer = q -> "[]";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    try (exchange) {
                        String query = String.valueOf(exchange.getRequestURI().getRawQuery());
                        asked.add(query);
                        var body = answer.apply(query).getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void pagesAreReadUntilAnEmptyOne() throws Exception {
        // 来源可能把每页条数压到更低，不满一页不代表读完
        answer =
                q ->
                        switch (q) {
                            case "area=1&page=1&size=500" -> "{\"data\":[{\"n\":1},{\"n\":2}]}";
                            case "area=1&page=2&size=500" -> "{\"data\":[{\"n\":3}]}";
                            default -> "{\"data\":[]}";
                        };
        var sheet = read("?area=1", new Paging(PageMode.PAGE, null, null, "size", 500, null, null));
        assertThat(sheet.rows()).containsExactly(List.of("1"), List.of("2"), List.of("3"));
        assertThat(asked).hasSize(3);
    }

    @Test
    void aDeclaredTotalSavesTheLastRequestAndIsChecked() throws Exception {
        answer =
                q ->
                        q.equals("p=0")
                                ? "{\"data\":[{\"n\":1}],\"page\":{\"total\":2}}"
                                : "{\"data\":[{\"n\":2}],\"page\":{\"total\":2}}";
        var paging = new Paging(PageMode.PAGE, "p", 0, null, null, null, "page.total");
        assertThat(read("", paging).rows()).hasSize(2);
        assertThat(asked).containsExactly("p=0", "p=1");

        answer =
                q ->
                        q.equals("p=0")
                                ? "{\"data\":[{\"n\":1}],\"page\":{\"total\":9}}"
                                : "{\"data\":[],\"page\":{\"total\":9}}";
        assertThatThrownBy(() -> read("", paging)).hasMessageContaining("少于接口声明的总条数");
        answer = q -> "{\"data\":[{\"n\":1}]}";
        assertThatThrownBy(() -> read("", paging)).hasMessageContaining("没有有效的总条数");
    }

    @Test
    void cursorsAreFollowedAsValuesOnly() throws Exception {
        // 游标是地址时也只作为参数，不会访问
        answer =
                q ->
                        q.equals("null")
                                ? "{\"data\":[{\"n\":1}],\"meta\":{\"next\":\"https://x.test/?a=1&b=2\"}}"
                                : "{\"data\":[{\"n\":2}],\"meta\":{\"next\":null}}";
        var paging = new Paging(PageMode.CURSOR, null, null, null, null, "meta.next", null);
        assertThat(read("", paging).rows()).hasSize(2);
        assertThat(asked).containsExactly("null", "cursor=https%3A%2F%2Fx.test%2F%3Fa%3D1%26b%3D2");
    }

    @Test
    void endlessOrBrokenPagesFail() {
        var pages = new Paging(PageMode.PAGE, null, null, null, null, null, null);
        var cursors = new Paging(PageMode.CURSOR, null, null, null, null, "next", null);
        answer = q -> "[{\"n\":1}]";
        assertThatThrownBy(() -> read("", pages)).hasMessageContaining("完全相同");
        answer = q -> "{\"data\":[{\"n\":" + asked.size() + "}],\"next\":\"same\"}";
        assertThatThrownBy(() -> read("", cursors)).hasMessageContaining("没有前进");
        asked.clear();
        answer = q -> "[{\"n\":" + asked.size() + "}]";
        assertThatThrownBy(() -> read("", pages)).hasMessageContaining("200 页");
        assertThat(asked).hasSize(200);
        answer = q -> q.equals("page=1") ? "[{\"n\":1}]" : "[{\"other\":1}]";
        assertThatThrownBy(() -> read("", pages)).isInstanceOf(BiException.class);
        answer = q -> "[]";
        assertThatThrownBy(() -> read("", pages)).hasMessageContaining("非空");
    }

    @Test
    void limitsApplyToAllPagesTogether() {
        var pages = new Paging(PageMode.PAGE, null, null, null, null, null, null);
        answer = q -> "[{\"n\":\"" + q + "x".repeat(60) + "\"}]";
        assertThatThrownBy(() -> read("", pages, 200)).isInstanceOf(IOException.class);
        assertThat(asked).hasSizeLessThan(5);

        String row = "{\"n\":1}";
        answer = q -> "[{\"n\":\"" + q + "\"}" + ("," + row).repeat(5999) + "]";
        asked.clear();
        assertThatThrownBy(() -> read("", pages)).hasMessageContaining("1 万行");
        assertThat(asked).hasSize(2);
    }

    @Test
    void settingsAreCheckedAtStartup() {
        assertThatThrownBy(() -> new Paging(PageMode.CURSOR, null, null, null, null, null, null))
                .hasMessageContaining("next");
        assertThatThrownBy(() -> new Paging(PageMode.PAGE, null, null, "size", null, null, null))
                .hasMessageContaining("size");
        var paging = new Paging(PageMode.PAGE, null, null, null, null, null, null);
        assertThatThrownBy(() ->
                        new Source(
                                "t",
                                "k",
                                "仓库",
                                DataSourceType.HIVE,
                                "",
                                null,
                                null,
                                null,
                                null,
                                paging,
                                null))
                .hasMessageContaining("API");
    }

    private FileSources.Sheet read(String query, Paging paging) throws IOException {
        return read(query, paging, LIMIT);
    }

    private FileSources.Sheet read(String query, @Nullable Paging paging, int limit)
            throws IOException {
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/rows" + query;
        return new SnapshotPages(
                        JsonMapper.builder().build(), Map.of(), limit, FileSources.Limits.FILE)
                .read(url, new byte[0], paging, false);
    }
}

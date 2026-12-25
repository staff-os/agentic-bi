package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties.PageMode;
import io.staffos.app.config.EnterpriseProperties.Paging;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 读取外部接口的全部数据。各页合计仍受快照的行数和字节上限约束，任何一页失败都不返回部分结果。 */
final class SnapshotPages {
    private static final int MAX_PAGES = 200;
    private static final int MAX_CURSOR = 2048;
    private static final int MAX_RESPONSE = 5242880;
    private static final Duration BUDGET = Duration.ofMinutes(2);

    private final JsonMapper mapper;
    private final Map<String, String> headers;
    private final List<List<String>> rows = new ArrayList<>();
    private final FileSources.Limits limits;
    private int left;
    private long items;
    private @Nullable List<String> keys;

    SnapshotPages(
            JsonMapper mapper, Map<String, String> headers, int limit, FileSources.Limits limits) {
        this.mapper = mapper;
        this.headers = headers;
        this.left = limit;
        this.limits = limits;
    }

    /** 每行一个 JSON 对象的响应，逐行解析。 */
    FileSources.Sheet lines(String url, byte[] body, boolean emptyAllowed) throws IOException {
        byte[] data = EnterpriseHttp.request(url, headers, body, left);
        try (var lines =
                new BufferedReader(
                        new InputStreamReader(
                                new ByteArrayInputStream(data), StandardCharsets.UTF_8))) {
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                if (!line.isBlank()) {
                    append(mapper.createArrayNode().add(mapper.readTree(line)));
                }
            }
        }
        return result(emptyAllowed);
    }

    FileSources.Sheet read(String url, byte[] body, @Nullable Paging paging, boolean emptyAllowed)
            throws IOException {
        if (paging == null) {
            append(data(fetch(url, body)));
        } else {
            all(url, paging);
        }
        return result(emptyAllowed);
    }

    private FileSources.Sheet result(boolean emptyAllowed) {
        if (keys != null) {
            return FileSources.validated(rows);
        }
        if (emptyAllowed) {
            return FileSources.EMPTY;
        }
        throw invalid("请返回非空对象数组或 data 数组");
    }

    private void all(String url, Paging paging) throws IOException {
        long started = System.nanoTime();
        boolean cursors = paging.mode() == PageMode.CURSOR;
        Integer start = paging.start();
        int first = start == null ? 1 : start;
        String at = cursors ? null : String.valueOf(first);
        JsonNode previous = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            if (System.nanoTime() - started > BUDGET.toNanos()) {
                throw new IOException("分页读取超时");
            }
            var root = fetch(address(url, paging, at), new byte[0]);
            var data = data(root);
            if (!data.isEmpty() && data.equals(previous)) {
                throw invalid("相邻两页的数据完全相同，请检查分页参数");
            }
            append(data);
            previous = data;
            long total = total(root, paging);
            String next = cursors ? cursor(root, paging, at) : String.valueOf(first + page + 1);
            boolean last = cursors ? next == null : data.isEmpty() || total >= 0 && items >= total;
            if (last) {
                if (items < total) {
                    throw invalid("取得的数据少于接口声明的总条数");
                }
                return;
            }
            at = next;
        }
        throw invalid("分页超过 " + MAX_PAGES + " 页，请增大每页条数或缩小范围");
    }

    private JsonNode fetch(String url, byte[] body) throws IOException {
        byte[] data = EnterpriseHttp.request(url, headers, body, Math.min(left, MAX_RESPONSE));
        left -= data.length;
        return mapper.readTree(data);
    }

    private static JsonNode data(JsonNode root) {
        var data = root.isArray() ? root : root.path("data");
        if (!data.isArray()) {
            throw invalid("请返回非空对象数组或 data 数组");
        }
        return data;
    }

    private void append(JsonNode data) {
        for (var item : data) {
            if (!item.isObject()) {
                throw invalid("请返回非空对象数组或 data 数组");
            }
            if (keys == null) {
                keys = List.copyOf(item.propertyNames());
                FileSources.append(rows, keys, limits);
            }
            if (item.size() != keys.size()) {
                throw invalid("各行字段必须一致");
            }
            var row = new ArrayList<String>();
            for (String key : keys) {
                var value = item.path(key);
                if (value.isMissingNode() || value.isContainer()) {
                    throw invalid("请提供字段一致的平铺数据");
                }
                row.add(value.isNull() ? "" : value.asString());
            }
            FileSources.append(rows, row, limits);
            items++;
        }
    }

    private static long total(JsonNode root, Paging paging) {
        String path = paging.total();
        if (path == null) {
            return -1;
        }
        var value = find(root, path);
        if (!value.isIntegralNumber() || value.asLong() < 0) {
            throw invalid("响应中没有有效的总条数");
        }
        return value.asLong();
    }

    /** 下一页的游标，读完时为空。只作为参数值使用，不会访问响应中给出的地址。 */
    private static @Nullable String cursor(JsonNode root, Paging paging, @Nullable String current) {
        var value = find(root, String.valueOf(paging.next()));
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (value.isContainer() || value.isBoolean()) {
            throw invalid("响应中的游标需为文本或数字");
        }
        String next = value.asString();
        if (next.isBlank()) {
            return null;
        }
        if (next.length() > MAX_CURSOR || next.equals(current)) {
            throw invalid("响应中的游标无效或没有前进");
        }
        return next;
    }

    private static JsonNode find(JsonNode root, String path) {
        var node = root;
        for (String name : path.split("[.]")) {
            node = node.path(name);
        }
        return node;
    }

    private static String address(String url, Paging paging, @Nullable String at) {
        var result = new StringBuilder(url);
        if (at != null) {
            parameter(result, String.valueOf(paging.param()), at);
        }
        String size = paging.sizeParam();
        if (size != null) {
            parameter(result, size, String.valueOf(paging.size()));
        }
        return result.toString();
    }

    static void parameter(StringBuilder url, String name, String value) {
        url.append(url.indexOf("?") < 0 ? '?' : '&')
                .append(URLEncoder.encode(name, StandardCharsets.UTF_8))
                .append('=')
                .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }
}

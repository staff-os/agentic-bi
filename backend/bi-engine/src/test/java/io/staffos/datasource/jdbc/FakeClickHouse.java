package io.staffos.datasource.jdbc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Answers the ClickHouse HTTP protocol with one text column, enough to run the real driver without
 * a server and to see what it sends.
 */
final class FakeClickHouse implements AutoCloseable {
    /** One request: the decoded query string with the database, and the SQL. */
    record Request(String settings, String sql) {}

    private final HttpServer server;
    final List<Request> requests = new CopyOnWriteArrayList<>();

    /** When set, every request fails with this server error code. */
    volatile int errorCode;

    FakeClickHouse() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::answer);
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    /** The last request whose SQL contains {@code text}. */
    Request last(String text) {
        return requests.stream()
                .filter(r -> r.sql().contains(text))
                .reduce((a, b) -> b)
                .orElseThrow();
    }

    private void answer(HttpExchange x) throws IOException {
        String query = x.getRequestURI().getRawQuery();
        String sql = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(
                new Request(
                        (query == null ? "" : URLDecoder.decode(query, StandardCharsets.UTF_8))
                                + "&database="
                                + x.getRequestHeaders().getFirst("X-ClickHouse-Database"),
                        sql));
        byte[] body;
        int status = 200;
        if (errorCode != 0) {
            status = 500;
            x.getResponseHeaders().add("X-ClickHouse-Exception-Code", String.valueOf(errorCode));
            body =
                    ("Code: " + errorCode + ". DB::Exception: refused")
                            .getBytes(StandardCharsets.UTF_8);
        } else if (sql.isBlank()) {
            body = "Ok.\n".getBytes(StandardCharsets.UTF_8);
        } else {
            x.getResponseHeaders().add("X-ClickHouse-Format", "RowBinaryWithNamesAndTypes");
            x.getResponseHeaders().add("X-ClickHouse-Timezone", "UTC");
            body =
                    sql.contains("timezone()")
                            ? row(
                                    List.of("user", "timezone", "version"),
                                    List.of("bi", "UTC", "24.8.1.1"))
                            : row(
                                    List.of(
                                            sql.contains("server_version")
                                                    ? "server_version"
                                                    : "v"),
                                    List.of("24.8.1.1"));
        }
        x.sendResponseHeaders(status, body.length);
        x.getResponseBody().write(body);
        x.close();
    }

    private static byte[] row(List<String> names, List<String> values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(names.size());
        names.forEach(n -> text(out, n));
        names.forEach(n -> text(out, "String"));
        values.forEach(v -> text(out, v));
        return out.toByteArray();
    }

    private static void text(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write(b.length);
        out.writeBytes(b);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}

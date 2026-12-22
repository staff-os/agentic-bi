package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.staffos.app.config.EnterpriseProperties;
import io.staffos.app.config.EnterpriseProperties.Route;
import io.staffos.app.config.EnterpriseProperties.Source;
import io.staffos.common.BiException;
import io.staffos.datasource.DataSourceType;
import io.staffos.monitor.Channel;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class EnterpriseTest {
  private HttpServer server;
  private String url;
  private final JsonMapper json = JsonMapper.builder().build();
  private final AtomicReference<String> response = new AtomicReference<>("");
  private final ConcurrentHashMap<String, String> received = new ConcurrentHashMap<>();

  @BeforeEach
  void setup() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            received.put(
                exchange.getRequestURI().getPath(),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var data = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
          }
        });
    server.start();
    url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
  }

  @AfterEach
  void close() {
    server.stop(0);
  }

  @Test
  void snapshots() throws Exception {
    var api = new Source("t", "x1", "接口", DataSourceType.API, url, null, "key", null, null);
    var click =
        new Source(
            "t",
            "x2",
            "数仓",
            DataSourceType.CLICKHOUSE,
            url + "ch",
            "reader",
            "",
            "SELECT * FROM orders",
            null);
    var reader =
        new ExternalSnapshots(
            new EnterpriseProperties(List.of(api, click), List.of()),
            null,
            json,
            new SnapshotDrivers("."));
    response.set("[{\"name\":\"华东\",\"value\":1},{\"value\":2,\"name\":\"华南\"}]");
    assertThat(reader.load(api).rows().getLast()).containsExactly("华南", "2");
    response.set("{\"data\":[{\"amount\":123.50}]}");
    assertThat(reader.load(click).labels()).containsExactly("amount");
    assertThat(received.get("/ch")).isEqualTo("SELECT * FROM orders FORMAT JSON");
    for (String bad : List.of("[]", "[{\"v\":{}}]", "[{\"v\":1},{\"a\":2}]", "bad")) {
      response.set(bad);
      assertThatThrownBy(() -> reader.load(api)).isInstanceOf(BiException.class);
    }
    try (var conn = DriverManager.getConnection("jdbc:h2:mem:enterprise");
        var stmt = conn.createStatement();
        var result = stmt.executeQuery("SELECT '成都' AS city,123 AS amount")) {
      var table = ExternalSnapshots.readRows(result);
      assertThat(table.labels()).containsExactly("CITY", "AMOUNT");
      assertThat(table.rows().getFirst()).containsExactly("成都", "123");
    }
  }

  @Test
  void scheduledRefreshIsOptIn() {
    assertThat(refreshing(null).scheduled()).isFalse();
    assertThat(refreshing(Duration.ZERO).scheduled()).isFalse();
    assertThat(refreshing(Duration.ofHours(1)).scheduled()).isTrue();
    assertThatThrownBy(() -> refreshing(Duration.ofHours(-1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Source refreshing(Duration every) {
    return new Source("t", "x", "接口", DataSourceType.API, "", null, null, null, every);
  }

  @Test
  void sharedChannelOmitsPrivateDetails() throws Exception {
    var route = new Route("t", "alice", Channel.WEBHOOK, url + "team", false);
    new EnterprisePush(new EnterpriseProperties(List.of(), List.of(route)), json)
        .send("t", "alice", Channel.WEBHOOK, "薪资", "30000", 1);
    assertThat(received.get("/team")).contains("智析 BI").doesNotContain("alice", "薪资", "30000");
  }

  @Test
  void enterpriseDeliveryUsesScopedRouteAndRetries() throws Exception {
    var channels = List.of(Channel.FEISHU, Channel.DINGTALK, Channel.WECOM, Channel.WEBHOOK);
    var settings =
        new EnterpriseProperties(
            List.of(),
            channels.stream().map(c -> new Route("t", "alice", c, url + c.name(), true)).toList());
    var push = new EnterprisePush(settings, json);
    var jdbc = OperationsTest.database();
    var clock = Clock.systemUTC();
    var out = new OutboxMail(jdbc, clock, push);
    var queue = new MailQueue(push, jdbc, clock, "", 0, "", "", "", false);
    for (Channel c : channels) {
      assertThat(out.configured("wrong", "alice", c)).isFalse();
      assertThat(out.configured("t", "bob", c)).isFalse();
      out.push("plan", "t", "alice", c, "提醒", "订单");
    }
    response.set("{\"code\":1,\"errcode\":1}");
    queue.dispatch();
    assertThat(queue.history("plan")).filteredOn(s -> s.state().equals("RETRY")).hasSize(3);
    assertThat(json.readTree(received.get("/FEISHU")).at("/content/text").asString())
        .isEqualTo("提醒\n订单");
    for (String c : List.of("/DINGTALK", "/WECOM")) {
      assertThat(json.readTree(received.get(c)).at("/text/content").asString()).isEqualTo("提醒\n订单");
    }
    assertThat(json.readTree(received.get("/WEBHOOK")).path("recipient").asString())
        .isEqualTo("alice");
    jdbc.sql("UPDATE report_outbox SET next_at=NULL").update();
    response.set("{\"code\":0,\"errcode\":0}");
    queue.dispatch();
    assertThat(queue.history("plan")).hasSize(4).allMatch(s -> s.state().equals("SENT"));
    assertThat(queue.history("plan")).filteredOn(s -> s.attempts() == 1).hasSize(1);
  }
}

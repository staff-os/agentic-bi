package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.monitor.Channel;
import io.staffos.scheduler.Delivery;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

class OperationsTest {
  private final Clock clock = Clock.fixed(Instant.parse("2026-12-14T10:00:00Z"), ZoneOffset.UTC);
  private final JdbcClient jdbc = database();

  static JdbcClient database() {
    var db =
        new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    new ResourceDatabasePopulator(
            new ClassPathResource("db/migration/V1__platform.sql"),
            new ClassPathResource("db/migration/V2__datasource.sql"),
            new ClassPathResource("db/migration/V11__session_pin.sql"),
            new ClassPathResource("db/migration/V14__operations.sql"),
            new ClassPathResource("db/migration/V15__workflows.sql"),
            new ClassPathResource("db/migration/V6__permissions.sql"),
            new ClassPathResource("db/migration/V19__enterprise.sql"),
            new ClassPathResource("db/migration/V22__report_push.sql"))
        .execute(db);
    return JdbcClient.create(db);
  }

  /** 只发邮件的部署：没有机器人绑定，也没有访问地址。 */
  private OutboxDeliveryChannel outbox() {
    var json = JsonMapper.builder().build();
    var push =
        new EnterprisePush(
            new io.staffos.app.config.EnterpriseProperties(List.of(), List.of(), null), json);
    return new OutboxDeliveryChannel(
        jdbc,
        new OutboxMail(jdbc, clock, push),
        new JdbcReportStore(jdbc, json),
        new ReportRecipients(new JdbcUserDirectory(jdbc), push, clock));
  }

  private ReportScheduler scheduler() {
    return new ReportScheduler(
        clock,
        s -> new ReportOutcome(true, s.name(), "正文", "HIGH", List.of()),
        outbox(),
        new JdbcReportStore(jdbc, JsonMapper.builder().build()));
  }

  @Test
  void restartRestoresPlanAndHistoryAndOnlyOneNodeClaimsEachTick() {
    var s =
        new ReportSchedule(
            "p",
            "流量周报",
            new Scope("t", "w", "u", Set.of("analyst"), Map.of(), 1),
            "weekly-business-report",
            "0 0 9 * * MON",
            "UTC",
            Map.of("metrics", List.of("traffic")),
            List.of("a@example.org"),
            true,
            clock.instant().minusSeconds(7200),
            List.of(Channel.EMAIL),
            List.of());
    scheduler().register(s);
    var node = scheduler();
    assertThat(node.schedules()).containsExactly(s);
    assertThat(node.tick()).extracting(Delivery::status).containsExactly(Delivery.Status.DELIVERED);
    assertThat(scheduler().tick()).isEmpty();
    assertThat(scheduler().deliveries("p")).hasSize(1);
    assertThat(
            new JdbcReportStore(jdbc, JsonMapper.builder().build())
                .claim("p", s.createdAt(), clock.instant()))
        .isFalse();
    node.enable("p", false);
    assertThat(scheduler().schedules().getFirst().enabled()).isFalse();
    node.enable("p", true);
    assertThat(scheduler().next(s).toInstant()).isAfter(clock.instant());
    node.remove("p");
    assertThat(scheduler().schedules()).isEmpty();
  }

  @Test
  void plansStoredBeforeChannelsExistedStillSendMailOnly() {
    var node = scheduler();
    jdbc.sql("INSERT INTO report_plan(id,payload,enabled,cursor_at) VALUES('old',?,TRUE,?)")
        .params(
            "{\"id\":\"old\",\"name\":\"周报\",\"owner\":{\"tenant\":\"t\",\"workspace\":\"w\",\"userId\":\"u\",\"roles\":[\"analyst\"],\"attributes\":{},\"clearance\":1},\"skill\":\"weekly-business-report\",\"cron\":\"0 0 9 * * MON\",\"zone\":\"UTC\",\"variables\":{},\"recipients\":[\"a@example.org\"],\"enabled\":true,\"createdAt\":\"2026-12-14T08:00:00Z\"}",
            java.sql.Timestamp.from(clock.instant()))
        .update();
    var plan = node.schedules().getFirst();
    assertThat(plan.channels()).containsExactly(Channel.EMAIL);
    assertThat(plan.members()).isEmpty();
    assertThat(node.runNow("old").detail()).isEqualTo("已提交发件箱，收件人数  1（可信度 HIGH）");
    assertThat(
            jdbc.sql("SELECT channel||':'||recipients||':'||body FROM report_outbox")
                .query(String.class)
                .list())
        .containsExactly("EMAIL:a@example.org:正文");
  }

  @Test
  void theSameRunIsNeverQueuedTwice() {
    var plan =
        new ReportSchedule(
            "p",
            "周报",
            new Scope("t", "w", "u", Set.of("analyst"), Map.of(), 1),
            "weekly-business-report",
            "0 0 9 * * MON",
            "UTC",
            Map.of(),
            List.of("a@example.org"),
            true,
            clock.instant(),
            List.of(Channel.EMAIL),
            List.of());
    scheduler().register(plan);
    var outbox = outbox();
    var report = new ReportOutcome(true, "周报", "正文", "HIGH", List.of());
    var receipt = outbox.deliver(plan, report, clock.instant());
    assertThatThrownBy(() -> outbox.deliver(plan, report, clock.instant()))
        .isInstanceOf(BiException.class)
        .hasMessageContaining("未重复发送");
    assertThat(outbox.queued("p")).isEqualTo(1);
    var store = new JdbcReportStore(jdbc, JsonMapper.builder().build());
    assertThat(store.report(receipt.reportId()).orElseThrow().outcome()).isEqualTo(report);
    outbox.deliver(plan, report, clock.instant().plusSeconds(1));
    assertThat(outbox.queued("p")).isEqualTo(2);
  }

  @Test
  void smtpRetriesAndSendsOnlyOnce() throws Exception {
    var push =
        new EnterprisePush(
            new io.staffos.app.config.EnterpriseProperties(List.of(), List.of(), null),
            tools.jackson.databind.json.JsonMapper.builder().build());
    new OutboxMail(jdbc, clock, push).send("p", "流量周报", "设备数据", List.of("test@example.org"));
    try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      server.setSoTimeout(10000);
      var queue =
          new MailQueue(
              push,
              jdbc,
              clock,
              "127.0.0.1",
              server.getLocalPort(),
              "bi@example.org",
              "",
              "",
              false);
      try (var thread = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
        var reply =
            thread.submit(() -> {
              for (int attempt = 0; attempt < 4; attempt++) {
                try (var s = server.accept()) {
                  s.getOutputStream().write("421 later\r\n".getBytes(StandardCharsets.US_ASCII));
                }
              }
              try (var s = server.accept()) {
                s.setSoTimeout(5000);
                var in =
                    new BufferedReader(
                        new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                var out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.US_ASCII);
                out.print("220 localhost\r\n");
                out.flush();
                StringBuilder transcript = new StringBuilder();
                String line;
                boolean data = false;
                while ((line = in.readLine()) != null) {
                  transcript.append(line).append('\n');
                  if (data && !line.equals(".")) {
                    continue;
                  }
                  data = line.equals("DATA");
                  out.print(
                      data
                          ? "354 continue\r\n"
                          : line.equals("QUIT") ? "221 bye\r\n" : "250 ok\r\n");
                  out.flush();
                  if (line.equals("QUIT")) {
                    break;
                  }
                }
                return transcript.toString();
              }
            });
        for (int i = 1; i <= 4; i++) {
          queue.dispatch();
          var row = queue.history("p").getFirst();
          assertThat(row.attempts()).isEqualTo(i);
          assertThat(row.state()).isEqualTo(i == 4 ? "FAILED" : "RETRY");
          queue.dispatch();
          assertThat(queue.history("p").getFirst().attempts()).isEqualTo(i);
          jdbc.sql("UPDATE report_outbox SET next_at=NULL").update();
        }
        long id = queue.history("p").getFirst().id();
        queue.retry("p", id);
        queue.dispatch();
        queue.dispatch();
        assertThat(reply.get(10, TimeUnit.SECONDS))
            .contains("RCPT TO:<test@example.org>", "Subject:", "DATA");
        assertThat(queue.history("p").getFirst().state()).isEqualTo("SENT");
        assertThatThrownBy(() -> queue.retry("p", id)).isInstanceOf(BiException.class);
      }
    }
  }

  @Test
  void excelAndMalformedFiles() throws Exception {
    try (var book = new XSSFWorkbook();
        var buf = new ByteArrayOutputStream()) {
      var tab = book.createSheet();
      var header = tab.createRow(0);
      header.createCell(0).setCellValue("设备");
      header.createCell(1).setCellValue("流量");
      var data = tab.createRow(1);
      data.createCell(0).setCellValue("交换机");
      data.createCell(1).setCellValue(23);
      book.write(buf);
      var sheet =
          FileSources.parse(
              new MockMultipartFile(
                  "file", "data.xlsx", "application/octet-stream", buf.toByteArray()));
      assertThat(sheet.rows().getFirst()).containsExactly("交换机", "23");
    }
    for (String csv : List.of("x,x\na,b", "x,y\na,b,c", "x,y\n")) {
      assertThatThrownBy(() ->
              FileSources.parse(
                  new MockMultipartFile(
                      "file", "bad.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8))))
          .isInstanceOf(BiException.class);
    }
  }

  @Test
  void anotherNodeCanRestoreAndOnlyOneCanClaim() throws Exception {
    var first = new JdbcSessionStore(jdbc);
    var second = new JdbcSessionStore(jdbc);
    first.save(new io.staffos.agent.Session("s", "t", "alice", "任务", clock.instant()));
    var step =
        new io.staffos.agent.plan.TaskNode(
            "trend",
            "trend",
            "趋势",
            "query",
            Map.of("metric", "gmv"),
            List.of(),
            io.staffos.agent.plan.NodeStatus.TODO,
            null,
            null);
    var p =
        new io.staffos.agent.SessionStore.Proposal(
            "s",
            "analysis",
            List.of(step),
            io.staffos.query.protocol.FilterNode.leaf("area", "eq", "华东"),
            List.of("ds_trade"));
    first.propose("p", p);
    assertThat(second.proposal("p")).contains(p);
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var a = pool.submit(() -> first.claim("p"));
      var b = pool.submit(() -> second.claim("p"));
      assertThat(a.get()).isNotEqualTo(b.get());
    }
    first.release("p");
    assertThat(second.claim("p")).isTrue();
    first.delete("s");
    assertThat(second.proposal("p")).isEmpty();
  }

  @Test
  void withheldReportCanBeReviewedOnceAndRechecked() {
    var json = JsonMapper.builder().build();
    var store = new JdbcReportStore(jdbc, json);
    var owner = new Scope("t", "w", "owner", Set.of("analyst"), Map.of(), 1);
    var admin = new Scope("t", "w", "admin", Set.of("admin"), Map.of(), 3);
    var outbox = outbox();
    var failed =
        new ReportScheduler(
            clock,
            s -> new ReportOutcome(false, "周报", "待校验正文", "LOW", List.of("数字不一致")),
            outbox,
            store);
    failed.register(
        new ReportSchedule(
            "p",
            "周报",
            owner,
            "weekly-business-report",
            "0 0 9 * * MON",
            "UTC",
            Map.of(),
            List.of("test@example.org"),
            true,
            clock.instant(),
            List.of(Channel.EMAIL),
            List.of()));
    failed.runNow("p");
    var reviews = new ReportReviews(jdbc, json, scheduler(), clock);
    var row = reviews.list(admin).getFirst();
    assertThat(row.body()).isEqualTo("待校验正文");
    assertThat(reviews.list(owner).getFirst().body()).isEmpty();
    assertThat(reviews.list(new Scope("other", "w", "admin", Set.of("admin"), Map.of(), 3)))
        .isEmpty();
    assertThatThrownBy(() -> reviews.decide(owner, row.id(), true, "申请"))
        .isInstanceOf(BiException.class);
    assertThat(outbox.queued("p")).isZero();
    assertThat(reviews.decide(admin, row.id(), true, "已修正")).containsEntry("state", "DELIVERED");
    assertThatThrownBy(() -> reviews.decide(admin, row.id(), true, "重复"))
        .isInstanceOf(BiException.class);
    failed.runNow("p");
    var again = new ReportReviews(jdbc, json, failed, clock);
    assertThat(again.decide(admin, reviews.list(admin).getFirst().id(), true, "重新计算"))
        .containsEntry("state", "WITHHELD");
    reviews.decide(admin, reviews.list(admin).getFirst().id(), false, "驳回");
    assertThat(outbox.queued("p")).isEqualTo(1);
    assertThat(reviews.list(admin)).noneMatch(x -> x.state().equals("PENDING"));
  }

  @Test
  void liveProgressFollowsTheWorkerAcrossNodes() throws Exception {
    var json = JsonMapper.builder().build();
    var connected = new JdbcSessionEventStore(jdbc, json, clock);
    var worker = new JdbcSessionEventStore(jdbc, json, clock);
    var received = new java.util.ArrayList<String>();
    try (var sub = connected.subscribe("sid", e -> received.add(e.type()))) {
      worker.append("sid", "plan_confirmed", Map.of());
      connected.append("sid", "node_started", Map.of());
      worker.append("sid", "node_done", Map.of());
      connected.poll();
      connected.poll();
    }
    worker.append("sid", "turn_done", Map.of());
    connected.poll();
    assertThat(received).containsExactly("plan_confirmed", "node_started", "node_done");
  }
}

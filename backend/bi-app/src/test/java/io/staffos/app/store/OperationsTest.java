package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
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

  private static JdbcClient database() {
    var db =
        new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    new ResourceDatabasePopulator(
            new ClassPathResource("db/migration/V1__platform.sql"),
            new ClassPathResource("db/migration/V2__datasource.sql"),
            new ClassPathResource("db/migration/V14__operations.sql"))
        .execute(db);
    return JdbcClient.create(db);
  }

  private ReportScheduler scheduler() {
    return new ReportScheduler(
        clock,
        s -> new ReportOutcome(true, s.name(), "正文", "HIGH", List.of()),
        new OutboxDeliveryChannel(jdbc, clock),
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
            clock.instant().minusSeconds(7200));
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
  void smtpRetriesAndSendsOnlyOnce() throws Exception {
    new OutboxMail(jdbc, clock).send("p", "流量周报", "设备数据", List.of("test@example.org"));
    try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      server.setSoTimeout(10000);
      var queue =
          new MailQueue(
              jdbc, clock, "127.0.0.1", server.getLocalPort(), "bi@example.org", "", "", false);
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
}

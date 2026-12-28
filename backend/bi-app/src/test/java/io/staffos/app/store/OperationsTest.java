package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserProfile;
import io.staffos.monitor.Channel;
import io.staffos.scheduler.Delivery;
import io.staffos.scheduler.RecipientRun;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportRunner;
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
                        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        new ResourceDatabasePopulator(
                        new ClassPathResource("db/migration/V1__platform.sql"),
                        new ClassPathResource("db/migration/V2__datasource.sql"),
                        new ClassPathResource("db/migration/V5__monitor.sql"),
                        new ClassPathResource("db/migration/V11__session_pin.sql"),
                        new ClassPathResource("db/migration/V13__local_accounts.sql"),
                        new ClassPathResource("db/migration/V14__operations.sql"),
                        new ClassPathResource("db/migration/V15__workflows.sql"),
                        new ClassPathResource("db/migration/V6__permissions.sql"),
                        new ClassPathResource("db/migration/V7__freshness.sql"),
                        new ClassPathResource("db/migration/V19__enterprise.sql"),
                        new ClassPathResource("db/migration/V22__report_push.sql"),
                        new ClassPathResource(
                                "db/migration/V27__account_admin_and_login_attempts.sql"),
                        new ClassPathResource("db/migration/V28__datasource_upkeep.sql"),
                        new ClassPathResource("db/migration/V31__report_recipient.sql"),
                        new ClassPathResource("db/migration/V58__operation_diagnostics.sql"),
                        new ClassPathResource("db/migration/V62__task_delivery.sql"))
                .execute(db);
        return JdbcClient.create(db);
    }

    /** 只发邮件的部署：没有机器人绑定，也没有访问地址。 */
    private OutboxDeliveryChannel outbox() {
        var json = JsonMapper.builder().build();
        var push =
                new EnterprisePush(
                        new io.staffos.app.config.EnterpriseProperties(List.of(), List.of(), null),
                        json);
        return new OutboxDeliveryChannel(
                jdbc,
                new OutboxMail(jdbc, clock, push),
                new JdbcReportStore(jdbc, json),
                new ReportRecipients(new JdbcUserDirectory(jdbc), push, clock, List.of()));
    }

    private ReportScheduler scheduler() {
        return new ReportScheduler(
                clock,
                (s, m) -> new ReportOutcome(true, s.name(), "正文", "HIGH", List.of()),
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
                        List.of(),
                        ReportSchedule.Basis.OWNER,
                        List.of());
        scheduler().register(s);
        var node = scheduler();
        assertThat(node.schedules()).containsExactly(s);
        assertThat(node.tick())
                .extracting(Delivery::status)
                .containsExactly(Delivery.Status.DELIVERED);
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
                        "{\"id\":\"old\",\"name\":\"周报\",\"owner\":{\"tenant\":\"t\",\"workspace\":\"w\",\"userId\":\"u\",\"roles\":[\"analyst\"],\"attributes\":{},\"clearance\":1},\"skill\":\"weekly-business-report\",\"cron\":\"0"
                            + " 0 9 * *"
                            + " MON\",\"zone\":\"UTC\",\"variables\":{},\"recipients\":[\"a@example.org\"],\"enabled\":true,\"createdAt\":\"2026-12-14T08:00:00Z\"}",
                        java.sql.Timestamp.from(clock.instant()))
                .update();
        var plan = node.schedules().getFirst();
        assertThat(plan.channels()).containsExactly(Channel.EMAIL);
        assertThat(plan.members()).isEmpty();
        // 升级前的任务维持按创建者权限生成
        assertThat(plan.perRecipient()).isFalse();
        assertThat(plan.unapproved()).isEmpty();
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
                        List.of(),
                        ReportSchedule.Basis.OWNER,
                        List.of());
        scheduler().register(plan);
        var outbox = outbox();
        var report = new ReportOutcome(true, "周报", "正文", "HIGH", List.of());
        var receipt = outbox.deliver(plan, null, report, clock.instant());
        assertThatThrownBy(() -> outbox.deliver(plan, null, report, clock.instant()))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("未重复发送");
        assertThat(outbox.queued("p")).isEqualTo(1);
        var store = new JdbcReportStore(jdbc, JsonMapper.builder().build());
        assertThat(store.report(receipt.reportId()).orElseThrow().outcome()).isEqualTo(report);
        outbox.deliver(plan, null, report, clock.instant().plusSeconds(1));
        assertThat(outbox.queued("p")).isEqualTo(2);
    }

    private static final List<String> PEOPLE = List.of("ann", "ben", "cat");

    /** A schedule that computes one report per person, all of whom have an address. */
    private ReportSchedule perRecipient(ReportScheduler node) {
        var directory = new JdbcUserDirectory(jdbc);
        for (String user : PEOPLE) {
            directory.record(
                    new UserProfile(
                            new Scope("t", "w", user, Set.of("analyst"), Map.of(), 1),
                            user,
                            user + "@example.org",
                            clock.instant()));
        }
        return node.register(
                new ReportSchedule(
                        "p",
                        "周报",
                        new Scope("t", "w", "owner", Set.of("analyst"), Map.of(), 1),
                        "weekly-business-report",
                        "0 0 9 * * MON",
                        "UTC",
                        Map.of(),
                        List.of(),
                        true,
                        clock.instant().minusSeconds(7200),
                        List.of(Channel.EMAIL),
                        PEOPLE,
                        ReportSchedule.Basis.RECIPIENT,
                        List.of()));
    }

    private ReportScheduler node(ReportRunner runner) {
        return node(clock, runner);
    }

    private ReportScheduler node(Clock time, ReportRunner runner) {
        return new ReportScheduler(
                time, runner, outbox(), new JdbcReportStore(jdbc, JsonMapper.builder().build()));
    }

    private static ReportOutcome good(String member) {
        return new ReportOutcome(
                true, "周报", member + " 的数字", "HIGH", List.of(), "access-" + member);
    }

    private List<String> mails() {
        return jdbc.sql("SELECT recipients||':'||body FROM report_outbox ORDER BY id")
                .query(String.class)
                .list();
    }

    @Test
    void oneWithheldReportHoldsBackNobodyElseAndItsRecheckReachesOnlyItsRecipient() {
        var fixed = new java.util.concurrent.atomic.AtomicBoolean();
        var node =
                node((s, member) -> {
                    if ("ben".equals(member) && !fixed.get()) {
                        return new ReportOutcome(
                                false, "周报", "ben 的原文", "LOW", List.of("ben 的 123 不一致"));
                    }
                    if ("cat".equals(member)) {
                        throw new IllegalStateException("cat 的明细");
                    }
                    return good(String.valueOf(member));
                });
        perRecipient(node);
        var run = node.tick().getFirst();
        assertThat(run.status()).isEqualTo(Delivery.Status.DELIVERED);
        assertThat(run.reportId()).isNull();
        assertThat(run.recipients())
                .extracting(r -> r.user() + ":" + r.state())
                .containsExactly("ann:DELIVERED", "ben:WITHHELD", "cat:FAILED");
        assertThat(node.deliveries("p")).containsExactly(run);
        assertThat(mails()).containsExactly("ann@example.org:ann 的数字");
        // 创建者能看到进度，但看不到收件人的数字和原始报错
        assertThat(run.toString()).doesNotContain("123", "明细", "的数字");

        var owner = new Scope("t", "w", "owner", Set.of("analyst"), Map.of(), 1);
        var admin = new Scope("t", "w", "admin", Set.of("admin"), Map.of(), 3);
        var reviews = new ReportReviews(jdbc, JsonMapper.builder().build(), node, clock);
        assertThat(reviews.list(owner).getFirst().toString()).doesNotContain("原文", "123");
        var item = reviews.list(admin).getFirst();
        assertThat(item.recipient()).isEqualTo("ben");
        assertThat(item.body()).isEqualTo("ben 的原文");
        fixed.set(true);
        assertThat(reviews.decide(admin, item.id(), true, "重算"))
                .containsEntry("state", "DELIVERED");
        assertThat(mails()).containsExactly("ann@example.org:ann 的数字", "ben@example.org:ben 的数字");
        assertThat(node.tick()).isEmpty();
        assertThat(node.deliveries("p").getFirst().recipients().get(1).state())
                .isEqualTo(RecipientRun.State.DELIVERED);
        assertThat(node.deliveries("p")).hasSize(1);
        assertThat(mails()).hasSize(2);
    }

    @Test
    void anInterruptedRunContinuesWithThoseWhoAreLeft() {
        class Killed extends Error {
            private static final long serialVersionUID = 1L;
        }
        var dying =
                node((s, member) -> {
                    if ("ben".equals(member)) {
                        throw new Killed();
                    }
                    return good(String.valueOf(member));
                });
        perRecipient(dying);
        assertThatThrownBy(dying::tick).isInstanceOf(Killed.class);
        assertThat(mails()).hasSize(1);

        // 其他节点立即处理未开始的收件人，正在处理的那位等到确认中断后再接手
        ReportRunner healthy = (s, member) -> good(String.valueOf(member));
        node(healthy).tick();
        assertThat(mails()).containsExactly("ann@example.org:ann 的数字", "cat@example.org:cat 的数字");
        assertThat(node(healthy).deliveries("p").getFirst().status())
                .isEqualTo(Delivery.Status.RUNNING);
        var later = Clock.offset(clock, java.time.Duration.ofMinutes(16));
        node(later, healthy).tick();
        node(later, healthy).tick();
        assertThat(mails()).hasSize(3).last().isEqualTo("ben@example.org:ben 的数字");
        assertThat(node(healthy).deliveries("p"))
                .singleElement()
                .satisfies(d -> assertThat(d.status()).isEqualTo(Delivery.Status.DELIVERED));
    }

    @Test
    void aNodeThatWasOvertakenDoesNotSendAgain() {
        var store = new JdbcReportStore(jdbc, JsonMapper.builder().build());
        var later = Clock.offset(clock, java.time.Duration.ofMinutes(16));
        ReportRunner quick = (s, member) -> good(String.valueOf(member));
        var slow =
                node((s, member) -> {
                    if ("ann".equals(member)) {
                        node(later, quick).tick();
                    }
                    return good(String.valueOf(member));
                });
        perRecipient(slow);
        slow.tick();
        assertThat(mails()).hasSize(3).doesNotHaveDuplicates();
        assertThat(store.history("p").getFirst().recipients())
                .allMatch(r -> r.state() == RecipientRun.State.DELIVERED);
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
                                    s.getOutputStream()
                                            .write(
                                                    "421 later\r\n"
                                                            .getBytes(StandardCharsets.US_ASCII));
                                }
                            }
                            try (var s = server.accept()) {
                                s.setSoTimeout(5000);
                                var in =
                                        new BufferedReader(
                                                new InputStreamReader(
                                                        s.getInputStream(),
                                                        StandardCharsets.US_ASCII));
                                var out =
                                        new PrintWriter(
                                                s.getOutputStream(),
                                                true,
                                                StandardCharsets.US_ASCII);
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
                                                    : line.equals("QUIT")
                                                            ? "221 bye\r\n"
                                                            : "250 ok\r\n");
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
                                    "file",
                                    "data.xlsx",
                                    "application/octet-stream",
                                    buf.toByteArray()));
            assertThat(sheet.rows().getFirst()).containsExactly("交换机", "23");
        }
        for (String csv : List.of("x,x\na,b", "x,y\na,b,c", "x,y\n")) {
            assertThatThrownBy(() ->
                            FileSources.parse(
                                    new MockMultipartFile(
                                            "file",
                                            "bad.csv",
                                            "text/csv",
                                            csv.getBytes(StandardCharsets.UTF_8))))
                    .isInstanceOf(BiException.class);
        }
    }

    @Test
    void excelKeepsTheTimeOfDay() throws Exception {
        var sheet = FileSources.parse(orders("2026-12-09T10:30", "2026-12-10T00:00"));
        assertThat(sheet.rows().get(0).getFirst()).isEqualTo("2026-12-09 10:30:00");
        assertThat(sheet.rows().get(1).getFirst()).isEqualTo("2026-12-10");
        assertThat(sheet.types()).containsExactly("TIMESTAMP", "DECIMAL(38,12)");
        assertThat(FileSources.parse(orders("2026-12-09T00:00")).types().getFirst())
                .isEqualTo("DATE");
        // CSV 与 Excel 使用同一规则，便于两种格式互相更新
        assertThat(csv("时间,数量\n2026-12-09 10:30,1\n2026-12-10,2").types().getFirst())
                .isEqualTo("TIMESTAMP");
        assertThat(csv("时间,数量\n2026-12-09 25:30,1").types().getFirst()).startsWith("VARCHAR");
        assertThat(csv("时间,数量\n2026-12-09 10:30,1\n未知,2").types().getFirst()).startsWith("VARCHAR");
    }

    @Test
    void updatesFollowTheColumnTypesOfTheFirstImport() throws Exception {
        var files =
                new FileSources(
                        jdbc,
                        json,
                        new JdbcFreshnessStore(jdbc, json),
                        new SnapshotParts(jdbc, json));
        try {
            store("timed", csv("时间,数量\n2026-12-09 10:30:00,1"));
            update(files, "timed", 1, "时间,数量\n2026-12-10 08:15:30,2\n2026-12-11,3");
            assertThat(column(files, "timed"))
                    .containsExactly("2026-12-10T08:15:30", "2026-12-11T00:00");

            store("dated", csv("时间,数量\n2026-12-09,1"));
            assertThatThrownBy(() -> update(files, "dated", 1, "时间,数量\n2026-12-10 08:15:30,2"))
                    .hasMessageContaining("新数据包含时间");
            assertThat(column(files, "dated")).containsExactly("2026-12-09");

            // 识别时间之前导入的快照没有保存列类型：日期列继续按日期更新，时间文本仍是文本
            store(
                    "legacy",
                    new FileSources.Sheet(
                            List.of("时间", "数量"), List.of(List.of("2026-12-09", "1")), null));
            update(files, "legacy", 1, "时间,数量\n2026-12-10 08:15:30,2");
            update(files, "legacy", 2, "时间,数量\n2026-12-11 09:00:00,3");
            assertThat(column(files, "legacy")).containsExactly("2026-12-11");
            store(
                    "text",
                    new FileSources.Sheet(
                            List.of("时间", "数量"),
                            List.of(List.of("2026-12-09 10:30:00", "1")),
                            null));
            update(files, "text", 1, "时间,数量\n2026-12-10 08:15:30,2");
            assertThat(column(files, "text")).containsExactly("2026-12-10 08:15:30");
        } finally {
            files.close();
        }
    }

    private final JsonMapper json = JsonMapper.builder().build();

    private void store(String key, FileSources.Sheet sheet) {
        jdbc.sql(
                        "INSERT INTO"
                            + " data_source(ds_key,tenant,name,type,settings,built_in,status,created_by,created_at,updated_by,updated_at,version)"
                            + " VALUES(?,'t',?,'FILE',?,FALSE,'OK',"
                            + "'sam',CURRENT_TIMESTAMP,'sam',CURRENT_TIMESTAMP,1)")
                .params(key, key, "{\"database\":\"" + key + "\"}")
                .update();
        String payload = json.writeValueAsString(sheet);
        if (sheet.types() == null) {
            payload = payload.replace(",\"types\":null", "");
            assertThat(payload).doesNotContain("types");
        }
        jdbc.sql("INSERT INTO file_source(ds_key,token,payload) VALUES(?,?,?)")
                .params(key, key, payload)
                .update();
    }

    private static void update(FileSources files, String key, long version, String text) {
        files.refresh(
                new FileSources.Target(key, key, version),
                "orders.csv",
                text.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> column(FileSources files, String key) {
        return JdbcClient.create(files.pool(key))
                .sql("SELECT field_1 FROM uploaded_data ORDER BY field_2")
                .query((rs, i) -> {
                    Object v = rs.getObject(1);
                    return v instanceof java.sql.Timestamp t
                            ? t.toLocalDateTime().toString()
                            : String.valueOf(v);
                })
                .list();
    }

    private static MockMultipartFile orders(String... times) throws Exception {
        try (var book = new XSSFWorkbook();
                var buf = new ByteArrayOutputStream()) {
            var tab = book.createSheet();
            var header = tab.createRow(0);
            header.createCell(0).setCellValue("时间");
            header.createCell(1).setCellValue("数量");
            var style = book.createCellStyle();
            style.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd hh:mm"));
            for (int i = 0; i < times.length; i++) {
                var row = tab.createRow(i + 1);
                var cell = row.createCell(0);
                cell.setCellValue(java.time.LocalDateTime.parse(times[i]));
                cell.setCellStyle(style);
                row.createCell(1).setCellValue(i + 1);
            }
            book.write(buf);
            return new MockMultipartFile(
                    "file", "orders.xlsx", "application/octet-stream", buf.toByteArray());
        }
    }

    private static MockMultipartFile csvFile(String text) {
        return new MockMultipartFile(
                "file", "orders.csv", "text/csv", text.getBytes(StandardCharsets.UTF_8));
    }

    private static FileSources.Sheet csv(String text) {
        return FileSources.parse(csvFile(text));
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
                        List.of("ds_trade"),
                        io.staffos.query.protocol.TimeSpec.TimeRange.relative("last_n_days", 30));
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
                        (s, m) -> new ReportOutcome(false, "周报", "待校验正文", "LOW", List.of("数字不一致")),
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
                        List.of(),
                        ReportSchedule.Basis.OWNER,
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
        assertThat(reviews.decide(admin, row.id(), true, "已修正"))
                .containsEntry("state", "DELIVERED");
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
    void brokenSubscriberCannotBreakTheNextTurnOrHideItFromOtherTabs() throws Exception {
        var json = JsonMapper.builder().build();
        var connected = new JdbcSessionEventStore(jdbc, json, clock);
        var worker = new JdbcSessionEventStore(jdbc, json, clock);
        var broken = new java.util.ArrayList<Long>();
        var live = new java.util.ArrayList<Long>();
        for (var type : List.of("user_message", "intent", "answer", "turn_done")) {
            connected.append("sid", type, Map.of());
        }
        try (var old =
                        connected.subscribe(
                                "sid",
                                e -> {
                                    broken.add(e.seq());
                                    if (e.seq() == 6) {
                                        throw new IllegalStateException("旧连接的异步请求已结束");
                                    }
                                });
                var current = connected.subscribe("sid", e -> live.add(e.seq()))) {
            connected.append("sid", "user_message", Map.of("modelId", "rules"));
            connected.append("sid", "intent", Map.of());
            connected.append("sid", "answer", Map.of("engine", "规则引擎"));
            worker.append("sid", "turn_done", Map.of());
            connected.poll();
            connected.poll();
        }
        assertThat(broken).containsExactly(5L, 6L);
        assertThat(live).containsExactly(5L, 6L, 7L, 8L);
        assertThat(connected.after("sid", 4))
                .extracting(e -> e.seq())
                .containsExactlyElementsOf(live);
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

package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.staffos.app.store.JdbcReportStore;
import io.staffos.app.store.MailQueue;
import io.staffos.scheduler.ReportOutcome;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 按创建者权限生成的经营周报的多渠道投递。机器人和 SMTP 均为回环地址上的替身。 */
class ReportPushApiTest extends IsolatedApiTestSupport {
    private static final String BASE = "/api/v1/schedules";
    private static final String OK = "{\"errcode\":0,\"code\":0}";

    /** 键为渠道与接收人，例如 wecom/sam。 */
    private static final Map<String, List<String>> PUSHED = new ConcurrentHashMap<>();

    private static final Set<String> REJECTING = ConcurrentHashMap.newKeySet();
    private static final List<String> MAILS = new CopyOnWriteArrayList<>();
    private static HttpServer robots;
    private static ServerSocket smtp;

    @Autowired MailQueue queue;
    @Autowired JdbcReportStore reports;
    @Autowired JdbcClient jdbc;
    @Autowired JsonMapper mapper;

    @DynamicPropertySource
    static void localReceivers(DynamicPropertyRegistry config) throws IOException {
        config.add(
                "spring.datasource.url",
                () ->
                        "jdbc:h2:mem:report-push;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH");
        robots = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        robots.createContext(
                "/",
                exchange -> {
                    try (exchange) {
                        String key = exchange.getRequestURI().getPath().substring(1);
                        String body =
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8);
                        PUSHED.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(body);
                        byte[] reply =
                                (REJECTING.contains(key)
                                                ? "{\"errcode\":310000,\"code\":19024}"
                                                : OK)
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, reply.length);
                        exchange.getResponseBody().write(reply);
                    }
                });
        robots.start();
        smtp = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        Thread.ofVirtual().start(ReportPushApiTest::receiveMail);
        config.add("bi.smtp.host", () -> "127.0.0.1");
        config.add("bi.smtp.port", () -> smtp.getLocalPort());
        config.add("bi.smtp.from", () -> "bi@example.org");
        config.add("bi.smtp.starttls", () -> "false");
        config.add("bi.smtp.interval", () -> "PT1H");
        config.add("bi.enterprise.public-url", () -> "https://bi.example.com/app");
        route(config, 0, "sam", "WECOM", "wecom/sam", true);
        route(config, 1, "sam", "DINGTALK", "dingtalk/sam", true);
        route(config, 2, "sam", "FEISHU", "feishu/sam", true);
        route(config, 3, "bob", "WECOM", "wecom/bob", false);
        // alice 与 sam 绑定同一个群机器人
        route(config, 4, "alice", "WECOM", "wecom/sam", true);
    }

    private static void route(
            DynamicPropertyRegistry config,
            int i,
            String user,
            String channel,
            String path,
            boolean details) {
        String prefix = "bi.enterprise.routes[" + i + "].";
        String url = "http://127.0.0.1:" + robots.getAddress().getPort() + "/" + path;
        config.add(prefix + "tenant", () -> "t1");
        config.add(prefix + "recipient", () -> user);
        config.add(prefix + "channel", () -> channel);
        config.add(prefix + "url", () -> url);
        config.add(prefix + "include-details", () -> details);
    }

    private static void receiveMail() {
        while (!smtp.isClosed()) {
            try (Socket s = smtp.accept()) {
                s.setSoTimeout(5000);
                MAILS.add(converse(s));
            } catch (IOException e) {
                // 测试结束时关闭监听
            }
        }
    }

    private static String converse(Socket s) throws IOException {
        var in =
                new BufferedReader(
                        new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
        OutputStream out = s.getOutputStream();
        out.write("220 localhost\r\n".getBytes(StandardCharsets.US_ASCII));
        var transcript = new StringBuilder();
        boolean data = false;
        String line;
        while ((line = in.readLine()) != null) {
            transcript.append(line).append('\n');
            if (data && !line.equals(".")) {
                continue;
            }
            data = line.equals("DATA");
            String reply = data ? "354 go\r\n" : line.equals("QUIT") ? "221 bye\r\n" : "250 ok\r\n";
            out.write(reply.getBytes(StandardCharsets.US_ASCII));
            if (line.equals("QUIT")) {
                break;
            }
        }
        return transcript.toString();
    }

    @AfterAll
    static void stop() throws IOException {
        robots.stop(0);
        smtp.close();
    }

    @BeforeEach
    void clean() {
        jdbc.sql("DELETE FROM report_outbox").update();
        PUSHED.clear();
        REJECTING.clear();
        MAILS.clear();
    }

    @Test
    void oneRunReachesEveryChannelOnceAndTheLinkOpensTheFullReport() throws Exception {
        String sam = token("sam");
        String plan =
                create(
                        sam,
                        "['email','wecom','dingtalk','feishu']",
                        "['sam@example.com']",
                        "['sam']");
        REJECTING.add("dingtalk/sam");
        String run = body(as(post(BASE + "/" + plan + "/run"), sam));
        assertThat((String) JsonPath.read(run, "$.status")).isEqualTo("DELIVERED");
        assertThat((String) JsonPath.read(run, "$.detail"))
                .contains("邮件 1 个收件人", "企业微信 1 条", "钉钉 1 条", "飞书 1 条");
        String report = JsonPath.read(run, "$.reportId");

        queue.dispatch();
        queue.dispatch();
        String link = "https://bi.example.com/app/?report=" + report;
        String wecom = text("wecom/sam", "/text/content");
        assertThat(wecom).contains("推送周报", "GMV", "查看完整报告：" + link);
        assertThat(text("feishu/sam", "/content/text")).isEqualTo(wecom);
        assertThat(MAILS).hasSize(1);
        assertThat(MAILS.getFirst()).contains("RCPT TO:<sam@example.com>").doesNotContain(link);
        assertThat(states(sam, plan))
                .containsEntry("EMAIL", "SENT")
                .containsEntry("WECOM", "SENT")
                .containsEntry("FEISHU", "SENT")
                .containsEntry("DINGTALK", "RETRY");

        // 消息只有结论，分项依据留在全文中
        String full = body(as(get(BASE + "/reports/" + report), sam));
        String text = JsonPath.read(full, "$.body");
        assertThat(text.lines().filter(l -> l.startsWith("- "))).isNotEmpty();
        assertThat(text.lines().filter(l -> l.startsWith("- "))).noneMatch(wecom::contains);

        // 钉钉累计四次失败后手动重试，其他渠道不会再次收到
        for (int i = 0; i < 3; i++) {
            jdbc.sql("UPDATE report_outbox SET next_at=NULL WHERE state='RETRY'").update();
            queue.dispatch();
        }
        assertThat(states(sam, plan)).containsEntry("DINGTALK", "FAILED");
        List<Integer> failed =
                JsonPath.read(
                        body(as(get(BASE + "/" + plan + "/mail"), sam)),
                        "$[?(@.state=='FAILED')].id");
        REJECTING.clear();
        String retry = BASE + "/" + plan + "/mail/" + failed.getFirst() + "/retry";
        mvc.perform(as(post(retry), token("bob"))).andExpect(status().isForbidden());
        mvc.perform(as(post(retry), sam)).andExpect(status().isNoContent());
        mvc.perform(as(post(retry), sam)).andExpect(status().isConflict());
        queue.dispatch();
        assertThat(states(sam, plan)).containsEntry("DINGTALK", "SENT");
        var diagnose = "/api/v1/diagnostics/delivery?hours=24";
        mvc.perform(as(get(diagnose), sam)).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/v1/diagnostics/delivery?hours=6"), token("ada")))
                .andExpect(status().isBadRequest());
        String checked = body(as(get(diagnose), token("ada")));
        assertThat(checked).doesNotContain("sam", "@example", "推送周报", "GMV", "查看完整报告");
        var channels = list(checked, "$.channels[?(@.channel=='DINGTALK')]");
        assertThat(channels).hasSize(1);
        assertThat(channels.getFirst())
                .containsEntry("items", 1)
                .containsEntry("attempts", 5)
                .containsEntry("accepted", 1)
                .containsEntry("recovered", 1);
        assertThat(body(as(get(diagnose), token("ada")))).contains("DINGTALK");
        assertThat(PUSHED.get("dingtalk/sam")).hasSize(5);
        assertThat(PUSHED.get("wecom/sam")).hasSize(1);
        assertThat(MAILS).hasSize(1);
        drop(sam, plan);
        mvc.perform(as(get(BASE + "/reports/" + report), sam)).andExpect(status().isNotFound());
    }

    @Test
    void recipientsOpenTheCreatorsReportAndOthersCannot() throws Exception {
        String alice = token("alice");
        String plan = create(alice, "['wecom']", "[]", "['bob']");
        String run = body(as(post(BASE + "/" + plan + "/run"), alice));
        String report = JsonPath.read(run, "$.reportId");
        queue.dispatch();
        // 未开启详情的机器人只收到提醒和链接
        assertThat(text("wecom/bob", "/text/content"))
                .contains("有新的经营报告", "?report=" + report)
                .doesNotContain("推送周报", "GMV", "%");
        assertThat(MAILS).isEmpty();
        String path = BASE + "/reports/" + report;
        String own = body(as(get(path), alice));
        assertThat((String) JsonPath.read(own, "$.owner")).isEqualTo("alice");
        assertThat(body(as(get(path), token("bob")))).isEqualTo(own);
        mvc.perform(as(get(path), token("ada"))).andExpect(status().isOk());
        mvc.perform(as(get(path), token("sam"))).andExpect(status().isNotFound());
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        // 接收人只能打开全文，不能管理任务或查看投递记录
        mvc.perform(as(get(BASE + "/" + plan + "/mail"), token("bob")))
                .andExpect(status().isForbidden());
        drop(alice, plan);
    }

    @Test
    void membersWhoShareARobotGetOneMessage() throws Exception {
        String sam = token("sam");
        String plan = create(sam, "['wecom']", "[]", "['sam','alice','bob']");
        String run = body(as(post(BASE + "/" + plan + "/run"), sam));
        assertThat((String) JsonPath.read(run, "$.detail")).contains("企业微信 2 条", "alice 与 sam 共用");
        queue.dispatch();
        assertThat(PUSHED.get("wecom/sam")).hasSize(1);
        assertThat(PUSHED.get("wecom/bob")).hasSize(1);
        drop(sam, plan);
    }

    @Test
    void withheldReportsAreNotPushedUntilARecheckPasses() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String plan = create(sam, "['wecom','feishu']", "[]", "['sam']");
        reports.withhold(
                plan,
                Instant.now(),
                null,
                new ReportOutcome(false, "周报", "待审原文", "LOW", List.of("缺少依据")));
        queue.dispatch();
        assertThat(PUSHED).isEmpty();
        List<String> pending =
                JsonPath.read(
                        body(as(get(BASE + "/reviews"), ada)),
                        "$[?(@.scheduleId=='" + plan + "')].id");
        mvc.perform(
                        json(
                                post(BASE + "/reviews/" + pending.getFirst()),
                                ada,
                                q("{'approve':true,'note':'重新计算'}")))
                .andExpect(jsonPath("$.state").value("DELIVERED"));
        queue.dispatch();
        assertThat(PUSHED).containsOnlyKeys("wecom/sam", "feishu/sam");
        assertThat(text("wecom/sam", "/text/content")).doesNotContain("待审原文");
        drop(sam, plan);
    }

    @Test
    void bindingsAreCheckedAgainWhenTheReportRuns() throws Exception {
        String sam = token("sam");
        String plan = create(sam, "['wecom']", "[]", "['sam','bob']");
        jdbc.sql("UPDATE user_profile SET seen_at=? WHERE user_id='bob'")
                .param(java.sql.Timestamp.from(Instant.parse("2020-01-01T00:00:00Z")))
                .update();
        String run = body(as(post(BASE + "/" + plan + "/run"), sam));
        assertThat((String) JsonPath.read(run, "$.detail"))
                .contains("企业微信 1 条", "bob 超过 30 天未登录，未投递企业微信");
        jdbc.sql("UPDATE user_profile SET seen_at=(SELECT MAX(seen_at) FROM user_profile)")
                .update();
        drop(sam, plan);
    }

    @Test
    void refusesUnusableChannelsAndRecipients() throws Exception {
        String sam = token("sam");
        mvc.perform(as(get(BASE + "/options"), sam)).andExpect(jsonPath("$.push").value(true));
        refuse(sam, "[]", "[]", "['sam']", "至少选择一个投递渠道");
        refuse(sam, "['inbox']", "[]", "['sam']", "不支持");
        refuse(sam, "['wecom']", "[]", "[]", "企业消息接收人");
        refuse(sam, "['wecom']", "[]", "['nobody']", "nobody 不在用户目录中");
        refuse(sam, "['wecom','feishu']", "[]", "['sam','bob']", "bob 未绑定飞书");
        refuse(sam, "['email','wecom']", "[]", "['sam']", "收件邮箱");
        // 未传渠道的旧请求仍是邮件周报
        String old =
                body(
                        json(
                                post(BASE),
                                sam,
                                q(
                                        "{'name':'旧版','skill':'weekly-business-report','cron':'0 0"
                                            + " 9 * *"
                                            + " MON','variables':{'metrics':['gmv']},'recipients':['sam@example.com'],'basis':'owner'}")));
        assertThat((List<String>) JsonPath.read(old, "$.channels")).containsExactly("email");
        assertThat((List<String>) JsonPath.read(old, "$.members")).isEmpty();
        String plan = JsonPath.read(old, "$.id");
        String run = body(as(post(BASE + "/" + plan + "/run"), sam));
        assertThat((String) JsonPath.read(run, "$.detail")).startsWith("已提交发件箱，收件人数  1（可信度 ");
        drop(sam, plan);
    }

    private String request(String channels, String emails, String members) {
        return q(
                "{'name':'推送周报','skill':'weekly-business-report','cron':'0 0 9 * *"
                    + " MON','variables':{'metrics':['gmv'],'title':'推送周报'},'basis':'owner','channels':"
                        + channels
                        + ",'recipients':"
                        + emails
                        + ",'members':"
                        + members
                        + "}");
    }

    private String create(String token, String channels, String emails, String members)
            throws Exception {
        return JsonPath.read(
                body(json(post(BASE), token, request(channels, emails, members))), "$.id");
    }

    private void refuse(String token, String channels, String emails, String members, String why)
            throws Exception {
        String reply =
                mvc.perform(json(post(BASE), token, request(channels, emails, members)))
                        .andExpect(status().isBadRequest())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        assertThat(reply).contains(why).doesNotContain("127.0.0.1");
    }

    private void drop(String token, String plan) throws Exception {
        mvc.perform(as(delete(BASE + "/" + plan), token)).andExpect(status().isOk());
    }

    private Map<String, String> states(String token, String plan) throws Exception {
        var out = new java.util.HashMap<String, String>();
        for (var row : list(body(as(get(BASE + "/" + plan + "/mail"), token)), "$[*]")) {
            out.put((String) row.get("channel"), (String) row.get("state"));
        }
        return out;
    }

    private String text(String robot, String pointer) {
        return mapper.readTree(PUSHED.get(robot).getFirst()).at(pointer).asString();
    }
}

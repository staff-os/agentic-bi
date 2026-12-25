package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** 按收件人权限生成的经营周报。只检查发件箱，不向外发送。 */
@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:report-recipient;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            "bi.smtp.interval=PT1H",
            "bi.reports.mail-domains=partner.example",
            "bi.enterprise.public-url=https://bi.example.com/",
            "bi.enterprise.routes[0].tenant=t1",
            "bi.enterprise.routes[0].recipient=alice",
            "bi.enterprise.routes[0].channel=WECOM",
            "bi.enterprise.routes[0].url=http://127.0.0.1:1/alice",
            "bi.enterprise.routes[0].include-details=true",
            "bi.enterprise.routes[1].tenant=t1",
            "bi.enterprise.routes[1].recipient=bob",
            "bi.enterprise.routes[1].channel=WECOM",
            "bi.enterprise.routes[1].url=http://127.0.0.1:1/group",
            "bi.enterprise.routes[1].include-details=true",
            // 不在任务里的 sam 也绑定了同一个群机器人
            "bi.enterprise.routes[2].tenant=t1",
            "bi.enterprise.routes[2].recipient=sam",
            "bi.enterprise.routes[2].channel=WECOM",
            "bi.enterprise.routes[2].url=http://127.0.0.1:1/group",
            "bi.enterprise.routes[2].include-details=true",
        })
class ReportRecipientApiTest extends ApiTestSupport {
    private static final String BASE = "/api/v1/schedules";

    @Autowired JdbcClient jdbc;

    @BeforeEach
    void clean() {
        jdbc.sql("DELETE FROM report_outbox").update();
    }

    @Test
    void everyRecipientGetsAndOpensOnlyTheirOwnNumbers() throws Exception {
        String sam = token("sam");
        String plan = create(sam, "'channels':['email','wecom'],'members':['alice','bob']");
        String run = body(as(post(BASE + "/" + plan + "/run"), sam));
        assertThat((String) JsonPath.read(run, "$.status")).isEqualTo("DELIVERED");
        Map<String, String> reports = reports(run);
        assertThat(reports).containsOnlyKeys("alice", "bob");

        String east = JsonPath.read(open("alice", reports.get("alice")), "$.body");
        String south = JsonPath.read(open("bob", reports.get("bob")), "$.body");
        assertThat(east).contains("华东").doesNotContain("华南", "华北");
        assertThat(south).contains("华南").doesNotContain("华东", "华北");
        assertThat(mail("alice")).isEqualTo(east);
        assertThat(mail("bob")).isEqualTo(south);

        // 别人的链接打开的是自己的那一份
        String swapped = open("alice", reports.get("bob"));
        assertThat((String) JsonPath.read(swapped, "$.body")).isEqualTo(east);
        assertThat((String) JsonPath.read(swapped, "$.owner")).isEqualTo("alice");
        // 创建者只能看到进度，管理员可以查看每一份
        for (String id : reports.values()) {
            mvc.perform(as(get(BASE + "/reports/" + id), sam)).andExpect(status().isNotFound());
            mvc.perform(as(get(BASE + "/reports/" + id), token("guest")))
                    .andExpect(status().isNotFound());
        }
        assertThat((String) JsonPath.read(open("ada", reports.get("bob")), "$.body"))
                .isEqualTo(south);
        String history = body(as(get(BASE + "/" + plan + "/deliveries"), sam));
        assertThat(history).doesNotContain("华东", "华南", "GMV");

        // alice 独用机器人，消息带结论。bob 的机器人还绑定了其他人，只发提醒
        String conclusion = east.lines().findFirst().orElseThrow();
        assertThat(pushed("alice")).startsWith(conclusion.substring(0, 20));
        assertThat(pushed("bob")).isEqualTo("bob 的报告已生成，请登录智析 BI 查看。");
        drop(sam, plan);
    }

    @Test
    void aReportIsNoLongerShownAfterItsReadersPermissionsChange() throws Exception {
        String ada = token("ada");
        String plan = create(ada, "'channels':['email'],'members':['alice','bob']");
        Map<String, String> reports = reports(body(as(post(BASE + "/" + plan + "/run"), ada)));
        String before = JsonPath.read(open("alice", reports.get("alice")), "$.body");
        String grant = "/api/v1/permissions/users/alice/grant";
        mvc.perform(json(put(grant), ada, q("{'attrs':{'area':['华北']}}")))
                .andExpect(status().isOk());
        try {
            String refused =
                    mvc.perform(as(get(BASE + "/reports/" + reports.get("alice")), token("alice")))
                            .andExpect(status().isForbidden())
                            .andReturn()
                            .getResponse()
                            .getContentAsString(StandardCharsets.UTF_8);
            assertThat(refused).contains("数据权限在报告生成后有调整").doesNotContain("华东");
            Map<String, String> again = reports(body(as(post(BASE + "/" + plan + "/run"), ada)));
            assertThat((String) JsonPath.read(open("alice", again.get("alice")), "$.body"))
                    .isNotEqualTo(before);
        } finally {
            mvc.perform(json(put(grant), ada, q("{'attrs':{}}"))).andExpect(status().isOk());
        }
        drop(ada, plan);
    }

    @Test
    void recipientsWhoMayNotSeeTheMetricOrLeftAreSkipped() throws Exception {
        String sam = token("sam");
        String plan =
                JsonPath.read(
                        body(
                                json(
                                        post(BASE),
                                        sam,
                                        request("'channels':['email'],'members':['alice','sam']")
                                                .replace("\"gmv\"", "\"stock_qty\"")
                                                .replace("\"area\"", ""))),
                        "$.id");
        String run = body(as(post(BASE + "/" + plan + "/run"), sam));
        assertThat(states(run)).containsEntry("alice", "SKIPPED").containsEntry("sam", "DELIVERED");
        assertThat(run).contains("无权查看报告所选的指标或维度");
        drop(sam, plan);

        plan = create(sam, "'channels':['email'],'members':['bob']");
        jdbc.sql("UPDATE user_profile SET seen_at=? WHERE user_id='bob'")
                .param(java.sql.Timestamp.from(java.time.Instant.parse("2020-01-01T00:00:00Z")))
                .update();
        run = body(as(post(BASE + "/" + plan + "/run"), sam));
        assertThat((String) JsonPath.read(run, "$.status")).isEqualTo("FAILED");
        assertThat(run).contains("超过 30 天未登录");
        jdbc.sql("UPDATE user_profile SET seen_at=(SELECT MAX(seen_at) FROM user_profile)")
                .update();
        assertThat(count("report_outbox")).isEqualTo(1);
        drop(sam, plan);
    }

    @Test
    void recipientsMustBeAccounts() throws Exception {
        String sam = token("sam");
        refuse(sam, "'recipients':['someone@partner.example']", "没有唯一对应的账号");
        refuse(sam, "'members':[]", "请选择 1–50 位接收人");
        refuse(sam, "'members':['nobody']", "nobody 不在用户目录中");
        refuse(sam, "'members':['bob'],'basis':'everyone'", "按谁的数据权限");
        String plan = create(sam, "'recipients':['Alice@example.com']");
        String listed = body(as(get(BASE), sam));
        assertThat(JsonPath.<List<Object>>read(listed, "$[?(@.id=='" + plan + "')].members[*]"))
                .containsExactly("alice");
        assertThat(JsonPath.<List<Object>>read(listed, "$[?(@.id=='" + plan + "')].basis"))
                .containsExactly("recipient");
        drop(sam, plan);
    }

    @Test
    void addressesWithoutAnAccountNeedAnAllowedDomainAndAnAdministrator() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        refuse(sam, "'basis':'owner','recipients':['x@elsewhere.example']", "域名不在允许范围内");
        refuse(sam, "'basis':'owner','recipients':['x@sub.partner.example']", "域名不在允许范围内");
        String plan =
                create(sam, "'basis':'owner','recipients':['sam@example.com','x@Partner.example']");
        mvc.perform(as(post(BASE + "/" + plan + "/run"), sam)).andExpect(status().isConflict());
        mvc.perform(as(post(BASE + "/" + plan + "/approve"), sam))
                .andExpect(status().isForbidden());
        assertThat(count("report_outbox")).isZero();
        mvc.perform(as(post(BASE + "/" + plan + "/approve"), ada))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unapproved").isEmpty());
        mvc.perform(as(post(BASE + "/" + plan + "/run"), sam))
                .andExpect(jsonPath("$.status").value("DELIVERED"));
        // 站外邮箱没有账号，不能切换为按收件人权限生成
        mvc.perform(as(post(BASE + "/" + plan + "/per-recipient"), sam))
                .andExpect(status().isBadRequest());
        drop(sam, plan);
    }

    @Test
    void theCreatorMovesAScheduleToTheRecipientsOwnPermissions() throws Exception {
        String sam = token("sam");
        String plan =
                create(
                        sam,
                        "'basis':'owner','channels':['email','wecom'],'recipients':['bob@example.com'],'members':['alice']");
        String shared =
                JsonPath.read(body(as(post(BASE + "/" + plan + "/run"), sam)), "$.reportId");
        String creators = JsonPath.read(open("alice", shared), "$.body");
        mvc.perform(as(post(BASE + "/" + plan + "/per-recipient"), token("bob")))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(BASE + "/" + plan + "/per-recipient"), sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.basis").value("recipient"))
                .andExpect(jsonPath("$.recipients").isEmpty())
                .andExpect(jsonPath("$.members.length()").value(2));
        // 切换前的共享全文不再对成员开放
        mvc.perform(as(get(BASE + "/reports/" + shared), token("alice")))
                .andExpect(status().isNotFound());
        Map<String, String> own = reports(body(as(post(BASE + "/" + plan + "/run"), sam)));
        assertThat((String) JsonPath.read(open("alice", own.get("alice")), "$.body"))
                .isNotEqualTo(creators);
        drop(sam, plan);
    }

    private static String request(String targets) {
        return q(
                "{'name':'大区周报','skill':'weekly-business-report','cron':'0 0 9 * *"
                        + " MON','variables':{'metrics':['gmv'],'dimensions':['area']},"
                        + targets
                        + "}");
    }

    private String create(String token, String targets) throws Exception {
        return JsonPath.read(body(json(post(BASE), token, request(targets))), "$.id");
    }

    private void refuse(String token, String targets, String why) throws Exception {
        String reply =
                mvc.perform(json(post(BASE), token, request(targets)))
                        .andExpect(status().isBadRequest())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        assertThat(reply).contains(why);
    }

    private void drop(String token, String plan) throws Exception {
        mvc.perform(as(delete(BASE + "/" + plan), token)).andExpect(status().isOk());
        assertThat(count("report_recipient_run")).isZero();
    }

    private String open(String user, String report) throws Exception {
        return mvc.perform(as(get(BASE + "/reports/" + report), token(user)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private static Map<String, String> states(String run) {
        return column(run, "state");
    }

    private static Map<String, String> reports(String run) {
        return column(run, "reportId");
    }

    private static Map<String, String> column(String run, String key) {
        var out = new HashMap<String, String>();
        list(run, "$.recipients[*]")
                .forEach(r -> out.put((String) r.get("user"), (String) r.get(key)));
        return out;
    }

    private String mail(String user) {
        return queued("EMAIL", user + "@example.com");
    }

    private String pushed(String user) {
        return queued("WECOM", user);
    }

    private String queued(String channel, String to) {
        return jdbc.sql("SELECT body FROM report_outbox WHERE channel=? AND recipients=?")
                .params(channel, to)
                .query(String.class)
                .single();
    }

    private int count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single();
    }
}

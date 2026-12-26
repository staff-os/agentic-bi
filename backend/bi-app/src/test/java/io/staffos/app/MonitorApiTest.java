package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.JdbcMonitorStore;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MonitorRun;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

class MonitorApiTest extends ApiTestSupport {
    @Autowired JdbcClient jdbc;
    @Autowired JdbcMonitorStore store;
    @Autowired InboxStore inboxStore;

    @Test
    @Transactional
    void unreadFilterAppliesBeforeTheRowLimit() {
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        MessageBody content = new MessageBody(List.of(), List.of());
        for (int i = 0; i < 2; i++) {
            String id = "limit-" + i;
            inboxStore.add(
                    new InboxMessage(
                            id,
                            "t1",
                            "limit-user",
                            InboxMessage.Kind.ALERT,
                            null,
                            id,
                            id,
                            content,
                            now.plusSeconds(i),
                            i == 0 ? null : now.plusSeconds(2)));
        }
        assertThat(inboxStore.list("t1", "limit-user", null, 1))
                .extracting(InboxMessage::id)
                .containsExactly("limit-1");
        assertThat(inboxStore.list("t1", "limit-user", null, true, 1))
                .extracting(InboxMessage::id)
                .containsExactly("limit-0");
        assertThat(inboxStore.list("t2", "limit-user", null, true, 1)).isEmpty();
    }

    @Test
    @Transactional
    void markingUnreadRestoresOnlyTheRecipientsOriginalMessage() throws Exception {
        String alice = token("alice");
        String path = "/api/v1/inbox/reminder/unread";
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        inboxStore.markAllRead("t1", "alice", now);
        InboxMessage original =
                new InboxMessage(
                        "reminder",
                        "t1",
                        "alice",
                        InboxMessage.Kind.SYSTEM,
                        null,
                        "reminder",
                        "待办提醒",
                        new MessageBody(List.of(), List.of()),
                        now,
                        now);
        assertThat(inboxStore.add(original)).isTrue();
        mvc.perform(as(post(path), token("bob"))).andExpect(status().isNotFound());
        mvc.perform(as(post("/api/v1/inbox/missing/unread"), alice))
                .andExpect(status().isNotFound());
        assertThat(inboxStore.markUnread("t2", "alice", original.id())).isFalse();
        assertThat(inboxStore.unread("t1", "alice")).isZero();

        mvc.perform(as(post(path), alice)).andExpect(status().isNoContent());
        mvc.perform(as(post(path), alice)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/inbox/unread"), alice)).andExpect(jsonPath("$.count").value(1));
        mvc.perform(as(get("/api/v1/inbox?kind=SYSTEM&unreadOnly=true"), alice))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(original.id()));
        InboxMessage restored = inboxStore.list("t1", "alice", null, true, 1).getFirst();
        assertThat(restored.readAt()).isNull();
        assertThat(restored)
                .usingRecursiveComparison()
                .ignoringFields("readAt")
                .isEqualTo(original);
        mvc.perform(as(post("/api/v1/inbox/reminder/read"), alice))
                .andExpect(status().isNoContent());
        assertThat(inboxStore.unread("t1", "alice")).isZero();
    }

    private static String alert(String name, String recipients) {
        return q(
                "{'name':'"
                        + name
                        + "','spec':{'type':'alert','metric':'gmv','grain':'week','splitBy':'area',"
                        + "'condition':{'kind':'change','compare':'wow','direction':'down','percent':5},"
                        + "'time':'09:00','recipients':["
                        + recipients
                        + "],'channels':['inbox','email']}}");
    }

    @Test
    void anAlertReachesEachRecipientWithTheirOwnNumbers() throws Exception {
        String sam = token("sam");
        String alice = token("alice");
        mvc.perform(as(post("/api/v1/inbox/read-all"), alice)).andExpect(status().isOk());
        String created =
                body(
                        json(
                                post("/api/v1/monitor/alerts"),
                                sam,
                                alert("GMV 周环比", "'sam','alice','bob'")));
        String id = JsonPath.read(created, "$.id");
        assertThat((String) JsonPath.read(created, "$.condition")).isEqualTo("周环比下降超过 5%");
        assertThat((String) JsonPath.read(created, "$.spec.condition.compare")).isEqualTo("wow");

        String run = body(as(post("/api/v1/monitor/items/" + id + "/run"), sam));
        assertThat((String) JsonPath.read(run, "$.status")).isEqualTo("TRIGGERED");
        List<String> statuses = JsonPath.read(run, "$.recipients[*].status");
        assertThat(statuses).containsExactly("TRIGGERED", "TRIGGERED", "QUIET");

        mvc.perform(as(get("/api/v1/inbox/unread"), alice)).andExpect(jsonPath("$.count").value(1));
        String inbox = body(as(get("/api/v1/inbox?kind=ALERT"), alice));
        assertThat((String) JsonPath.read(inbox, "$[0].itemId")).isEqualTo(id);
        assertThat((String) JsonPath.read(inbox, "$[0].title")).isEqualTo("【告警】GMV 周环比 · 华东");
        assertThat((String) JsonPath.read(inbox, "$[0].body.actions[0].target"))
                .isEqualTo("为什么上周华东GMV下滑了");
        String msg = JsonPath.read(inbox, "$[0].id");
        mvc.perform(as(get("/api/v1/inbox?kind=ALERT&unreadOnly=true"), alice))
                .andExpect(jsonPath("$[0].id").value(msg));
        mvc.perform(as(get("/api/v1/inbox?kind=SYSTEM&unreadOnly=true"), alice))
                .andExpect(jsonPath("$").isEmpty());
        // Nobody else can mark it read.
        mvc.perform(as(post("/api/v1/inbox/" + msg + "/read"), token("bob")))
                .andExpect(status().isNotFound());
        mvc.perform(as(post("/api/v1/inbox/" + msg + "/read"), alice))
                .andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/inbox/unread"), alice)).andExpect(jsonPath("$.count").value(0));
        mvc.perform(as(get("/api/v1/inbox?unreadOnly=true"), alice))
                .andExpect(jsonPath("$").isEmpty());
        List<String> bobItems =
                JsonPath.read(body(as(get("/api/v1/inbox"), token("bob"))), "$[*].itemId");
        assertThat(bobItems).doesNotContain(id);

        // E-mails go to the outbox; the inbox has no repeats when it runs again.
        int mails =
                jdbc.sql("SELECT COUNT(*) FROM report_outbox WHERE schedule_id = ?")
                        .param(id)
                        .query(Integer.class)
                        .single();
        assertThat(mails).isEqualTo(2);
        body(as(post("/api/v1/monitor/items/" + id + "/run"), sam));
        List<String> aliceItems =
                JsonPath.read(body(as(get("/api/v1/inbox"), alice)), "$[*].itemId");
        assertThat(aliceItems).containsOnlyOnce(id);
        mvc.perform(as(get("/api/v1/monitor/items/" + id + "/runs"), sam))
                .andExpect(jsonPath("$.length()").value(2));

        // The caliber impact sees the rule.
        List<String> assets =
                JsonPath.read(
                        body(as(get("/api/v1/semantic/metrics/gmv/impact"), sam)), "$.assets");
        assertThat(assets).anyMatch(a -> a.contains("告警：GMV 周环比") && a.contains(id));

        mvc.perform(as(delete("/api/v1/monitor/items/" + id), sam))
                .andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/monitor/items/" + id), sam)).andExpect(status().isNotFound());
    }

    @Test
    void anAlertCanSayWhyWithEachRecipientsPermissions() throws Exception {
        String sam = token("sam");
        String rule =
                alert("GMV 自动分析", "'sam','alice'")
                        .replace("\"type\":\"alert\"", "\"type\":\"alert\",\"analyze\":true");
        String created = body(json(post("/api/v1/monitor/alerts"), sam, rule));
        String id = JsonPath.read(created, "$.id");
        assertThat((Boolean) JsonPath.read(created, "$.spec.analyze")).isTrue();
        body(as(post("/api/v1/monitor/items/" + id + "/run"), sam));
        for (String user : List.of("sam", "alice")) {
            List<String> texts =
                    JsonPath.read(
                            body(as(get("/api/v1/inbox?kind=ALERT"), token(user))),
                            "$[?(@.itemId=='" + id + "')].body.blocks[?(@.title=='自动分析')].text");
            assertThat(texts).as(user).hasSize(1);
            assertThat(texts.getFirst()).contains("同期发生，待核实：「直播推流平台故障").doesNotContain("主要原因");
        }
        rateOwnAnalysisOnly(id);
        int made =
                jdbc.sql("SELECT COUNT(*) FROM alert_analysis WHERE result IS NOT NULL")
                        .query(Integer.class)
                        .single();
        // 再次检查沿用已有结论，不重新计数。
        body(as(post("/api/v1/monitor/items/" + id + "/run"), sam));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM alert_analysis").query(Integer.class).single())
                .isEqualTo(made);
        mvc.perform(as(delete("/api/v1/monitor/items/" + id), sam))
                .andExpect(status().isNoContent());
    }

    private void rateOwnAnalysisOnly(String id) throws Exception {
        String alice = token("alice");
        List<String> findings =
                JsonPath.read(
                        body(as(get("/api/v1/inbox?kind=ALERT"), alice)),
                        "$[?(@.itemId=='"
                                + id
                                + "')].body.actions[?(@.kind=='rate_analysis')].target");
        assertThat(findings).hasSize(1);
        String analyses = "/api/v1/monitor/analyses";
        String path = analyses + "/" + findings.getFirst() + "/rating";
        String mine = "$[?(@.finding=='" + findings.getFirst() + "')].rating";
        assertThat((List<String>) JsonPath.read(body(as(get(analyses), alice)), mine))
                .containsOnlyNulls()
                .hasSize(1);
        String no = q("{'rating':'INACCURATE'}");
        for (String other : List.of("sam", "bob", "ada")) {
            assertThat(body(as(get(analyses), token(other)))).doesNotContain(findings.getFirst());
            mvc.perform(json(put(path), token(other), no)).andExpect(status().isNotFound());
        }
        mvc.perform(json(put(path), alice, "{}")).andExpect(status().isBadRequest());
        mvc.perform(json(put(path), alice, no)).andExpect(status().isOk());
        mvc.perform(json(put(path), alice, q("{'rating':'ACCURATE'}"))).andExpect(status().isOk());
        assertThat((List<String>) JsonPath.read(body(as(get(analyses), alice)), mine))
                .containsExactly("ACCURATE");
    }

    @Test
    void recipientsHandleTheirOwnAnomaliesOnly() throws Exception {
        String sam = token("sam");
        String alice = token("alice");
        String created =
                body(json(post("/api/v1/monitor/alerts"), sam, alert("GMV 跟踪", "'sam','alice'")));
        String id = JsonPath.read(created, "$.id");
        body(as(post("/api/v1/monitor/items/" + id + "/run"), sam));
        String mine = "$[?(@.itemId=='" + id + "')]";
        String listed = body(as(get("/api/v1/monitor/incidents"), alice));
        assertThat((List<String>) JsonPath.read(listed, mine + ".subject"))
                .containsExactly("华东 GMV");
        assertThat((List<String>) JsonPath.read(listed, mine + ".handling")).containsExactly("NEW");
        String incident = ((List<String>) JsonPath.read(listed, mine + ".id")).getFirst();
        String path = "/api/v1/monitor/incidents/" + incident;
        String working = q("{'handling':'WORKING','note':'等待直播团队确认'}");
        // 创建人和管理员也不能处理别人的异常。
        for (String other : List.of("sam", "bob", "ada")) {
            mvc.perform(json(put(path), token(other), working)).andExpect(status().isNotFound());
        }
        mvc.perform(json(put(path), alice, "{}")).andExpect(status().isBadRequest());
        mvc.perform(json(put(path), alice, working)).andExpect(status().isNoContent());
        listed = body(as(get("/api/v1/monitor/incidents"), alice));
        assertThat((List<String>) JsonPath.read(listed, mine + ".note"))
                .containsExactly("等待直播团队确认");
        // 再次检查同一周只更新进展。
        body(as(post("/api/v1/monitor/items/" + id + "/run"), sam));
        listed = body(as(get("/api/v1/monitor/incidents"), alice));
        assertThat((List<String>) JsonPath.read(listed, mine + ".handling"))
                .containsExactly("WORKING");
        assertThat((List<Integer>) JsonPath.read(listed, mine + ".periods")).containsExactly(1);
        mvc.perform(as(delete("/api/v1/monitor/items/" + id), sam))
                .andExpect(status().isNoContent());
        listed = body(as(get("/api/v1/monitor/incidents"), alice));
        assertThat((List<String>) JsonPath.read(listed, mine + ".id")).isEmpty();
    }

    @Test
    void ownersManageTheirItemsAndViewersCannotCreate() throws Exception {
        String alice = token("alice");
        String created =
                body(json(post("/api/v1/monitor/alerts"), alice, alert("我的告警", "'alice'")));
        String id = JsonPath.read(created, "$.id");
        int version = JsonPath.read(created, "$.version");

        String bob = token("bob");
        mvc.perform(as(get("/api/v1/monitor/items/" + id), bob)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/monitor/items"), bob))
                .andExpect(jsonPath("$.length()").value(0));

        String paused =
                body(
                        json(
                                put("/api/v1/monitor/items/" + id + "/enabled"),
                                alice,
                                q("{'enabled':false}")));
        assertThat((Boolean) JsonPath.read(paused, "$.enabled")).isFalse();
        assertThat((Object) JsonPath.read(paused, "$.next")).isNull();
        mvc.perform(
                        json(
                                put("/api/v1/monitor/items/" + id + "?version=" + version),
                                alice,
                                alert("改名", "'alice'")))
                .andExpect(status().isConflict());
        int now = JsonPath.read(paused, "$.version");
        mvc.perform(
                        json(
                                put("/api/v1/monitor/items/" + id + "?version=" + now),
                                alice,
                                alert("改名", "'alice'")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("改名"));

        String guest = token("guest");
        mvc.perform(as(get("/api/v1/monitor/capabilities"), guest))
                .andExpect(jsonPath("$.canCreate").value(false));
        mvc.perform(json(post("/api/v1/monitor/alerts"), guest, alert("x", "'guest'")))
                .andExpect(status().isForbidden());
        // A subscription body on the alert endpoint, an unknown recipient and bad JSON are refused.
        mvc.perform(
                        json(
                                post("/api/v1/monitor/alerts"),
                                alice,
                                q(
                                        "{'name':'x','spec':{'type':'subscription','dashboard':'d','recipients':['alice'],"
                                            + "'channels':['inbox'],'cadence':{'every':'day','time':'09:00'}}}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("这里只能新建告警规则"));
        mvc.perform(json(post("/api/v1/monitor/alerts"), alice, alert("x", "'carol'")))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/monitor/alerts"), alice, "{"))
                .andExpect(status().isBadRequest());

        List<String> people =
                JsonPath.read(body(as(get("/api/v1/monitor/recipients"), alice)), "$[*].user");
        assertThat(people).contains("alice", "bob", "guest", "sam");
    }

    @Test
    void aTrialFindsWithoutSendingAndSubscriptionsDigestDashboards() throws Exception {
        String alice = token("alice");
        String trial =
                body(
                        json(
                                post("/api/v1/monitor/alerts/try"),
                                alice,
                                q(
                                        "{'type':'alert','metric':'gmv','grain':'week','splitBy':'area',"
                                            + "'condition':{'kind':'change','compare':'wow','direction':'down',"
                                            + "'percent':5},'time':'09:00','recipients':['alice'],'channels':['inbox']}")));
        assertThat((String) JsonPath.read(trial, "$.checks[0].member")).isEqualTo("华东");
        assertThat((Boolean) JsonPath.read(trial, "$.checks[0].fired")).isTrue();
        List<String> titles = JsonPath.read(body(as(get("/api/v1/inbox"), alice)), "$[*].title");
        assertThat(titles).noneMatch(t -> t.contains("试运行"));

        // A shared dashboard with one widget, subscribed for alice and bob.
        String board =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), alice, q("{'title':'订阅用'}"))),
                        "$.id");
        String widget =
                body(
                        json(
                                post("/api/v1/dashboards/widgets/from-question"),
                                alice,
                                q("{'question':'上周各大区的GMV'}")));
        String w =
                new tools.jackson.databind.json.JsonMapper()
                        .writeValueAsString(JsonPath.read(widget, "$.widget"));
        String view = body(json(post("/api/v1/dashboards/" + board + "/widgets"), alice, w));
        int version = JsonPath.read(view, "$.version");
        body(
                json(
                        put("/api/v1/dashboards/" + board + "/visibility"),
                        alice,
                        q("{'visibility':'TENANT'}")));
        body(as(post("/api/v1/dashboards/" + board + "/publish?version=" + (version + 1)), alice));

        String sub =
                body(
                        json(
                                post("/api/v1/monitor/subscriptions"),
                                alice,
                                q(
                                        "{'name':'大区周报','spec':{'type':'subscription','dashboard':'"
                                                + board
                                                + "','cadence':{'every':'week','days':['mon'],'time':'09:00'},"
                                                + "'recipients':['alice','bob'],'channels':['inbox']}}")));
        String id = JsonPath.read(sub, "$.id");
        assertThat((String) JsonPath.read(sub, "$.cadence")).isEqualTo("每周一 09:00");
        assertThat((String) JsonPath.read(sub, "$.target")).isEqualTo("订阅用");
        String run = body(as(post("/api/v1/monitor/items/" + id + "/run"), alice));
        assertThat((String) JsonPath.read(run, "$.status"))
                .isEqualTo(MonitorRun.Status.SENT.name());
        String bobInbox = body(as(get("/api/v1/inbox?kind=SUBSCRIPTION"), token("bob")));
        List<List<String>> rows = JsonPath.read(bobInbox, "$[0].body.blocks[0].rows");
        assertThat((String) JsonPath.read(bobInbox, "$[0].itemId")).isEqualTo(id);
        assertThat(rows).extracting(r -> r.get(0)).containsExactly("华南");
        mvc.perform(as(post("/api/v1/inbox/read-all"), token("bob"))).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/inbox/unread"), token("bob")))
                .andExpect(jsonPath("$.count").value(0));
        assertThat(store.runs(id, 10)).hasSize(1);
    }

    @Test
    void severalConditionsAndAnomaliesSayWhichOnesHeld() throws Exception {
        String alice = token("alice");
        String spec =
                "{'type':'alert','metric':'gmv','grain':'week','splitBy':'area','match':'any',"
                        + "'conditions':[{'kind':'threshold','op':'<','value':1},"
                        + "{'kind':'change','compare':'wow','direction':'down','percent':5},"
                        + "{'kind':'anomaly','direction':'down'}],"
                        + "'time':'09:00','recipients':['alice'],'channels':['inbox']}";
        mvc.perform(json(post("/api/v1/monitor/alerts/try"), alice, q(spec)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checks[0].fired").value(true))
                .andExpect(jsonPath("$.checks[0].conditions[0].met").value(false))
                .andExpect(jsonPath("$.checks[0].conditions[0].judged").value(true))
                .andExpect(
                        jsonPath("$.checks[0].conditions[1].detail")
                                .value(org.hamcrest.Matchers.startsWith("-9.64%")))
                .andExpect(jsonPath("$.checks[0].conditions[2].label").value("异常下降"))
                .andExpect(jsonPath("$.checks[0].conditions[2].met").value(true))
                .andExpect(
                        jsonPath("$.checks[0].conditions[2].detail")
                                .value(org.hamcrest.Matchers.startsWith("正常区间 ¥")));

        String created =
                body(
                        json(
                                post("/api/v1/monitor/alerts"),
                                alice,
                                q("{'name':'组合','spec':" + spec + "}")));
        String id = JsonPath.read(created, "$.id");
        assertThat((String) JsonPath.read(created, "$.spec.match")).isEqualTo("any");
        assertThat((Integer) JsonPath.read(created, "$.spec.conditions.length()")).isEqualTo(3);
        assertThat((String) JsonPath.read(created, "$.condition"))
                .isEqualTo("任一满足：低于 1；周环比下降超过 5%；异常下降");
        String run = body(as(post("/api/v1/monitor/items/" + id + "/run"), alice));
        assertThat((String) JsonPath.read(run, "$.recipients[0].note"))
                .contains("周环比下降超过 5%：-9.64%", "异常下降：正常区间 ¥")
                .doesNotContain("低于");
        List<String> bodies =
                JsonPath.read(
                        body(as(get("/api/v1/inbox?kind=ALERT"), alice)),
                        "$[0].body.blocks[*].text");
        assertThat(bodies)
                .contains("条件：任一满足")
                .anyMatch(b -> b.startsWith("已满足 · 异常下降：正常区间 ¥"))
                .anyMatch(b -> b.startsWith("未满足 · 低于"));

        mvc.perform(
                        json(
                                post("/api/v1/monitor/alerts"),
                                alice,
                                q("{'name':'x','spec':" + spec.replace("'any'", "'some'") + "}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("条件关系只能是 all 或 any"));
    }

    @Test
    void alertsSavedBeforeConditionGroupsStillRun() throws Exception {
        String alice = token("alice");
        String id =
                JsonPath.read(
                        body(json(post("/api/v1/monitor/alerts"), alice, alert("旧告警", "'alice'"))),
                        "$.id");
        // The stored form from before groups and readiness existed.
        String old =
                q(
                        "{'type':'alert','metric':'gmv','grain':'week','where':{},'splitBy':'area',"
                            + "'condition':{'kind':'change','compare':'wow','direction':'down','percent':5.0},"
                            + "'time':'09:00','recipients':['alice'],'channels':['inbox']}");
        jdbc.sql("UPDATE monitor_item SET spec = ? WHERE id = ?").param(old).param(id).update();
        mvc.perform(as(get("/api/v1/monitor/items/" + id), alice))
                .andExpect(jsonPath("$.condition").value("周环比下降超过 5%"))
                .andExpect(jsonPath("$.spec.condition.kind").value("change"))
                .andExpect(jsonPath("$.spec.conditions").doesNotExist());
        mvc.perform(as(post("/api/v1/monitor/items/" + id + "/run"), alice))
                .andExpect(jsonPath("$.status").value("TRIGGERED"))
                .andExpect(jsonPath("$.recipients[0].note").value("华东（-9.64%）"));
    }
}

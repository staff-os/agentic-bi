package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.agent.event.SessionEventStore;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

/** Conversations through HTTP: fast path, plan confirmation, SSE replay and isolation. */
class AgentApiTest extends ApiTestSupport {

    private String newSession(String token) throws Exception {
        return JsonPath.read(
                body(json(post("/api/v1/sessions"), token, q("{'title':'测试'}"))), "$.id");
    }

    private void say(String sid, String token, String text) throws Exception {
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                token,
                                q("{'text':'" + text + "'}")))
                .andExpect(status().isAccepted());
    }

    /** Waits until the session has at least {@code turns} finished turns; returns the history. */
    private List<Map<String, Object>> waitTurns(String sid, String token, int turns)
            throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            String h = body(as(get("/api/v1/sessions/" + sid + "/history"), token));
            List<Map<String, Object>> events = list(h, "$");
            long done = events.stream().filter(e -> "turn_done".equals(e.get("type"))).count();
            if (done >= turns) {
                return events;
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Turn did not finish: " + h);
            }
            Thread.sleep(100);
        }
    }

    private static List<Object> types(List<Map<String, Object>> events) {
        return events.stream().map(e -> e.get("type")).toList();
    }

    @Test
    void overlappingMessageReturnsConflictBeforeAcknowledgement(@Autowired SessionEventStore store)
            throws Exception {
        var alice = token("alice");
        var sid = newSession(alice);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        // 暂停第一次投递，确保第二个请求到达时第一轮仍在处理。
        try (var subscription =
                store.subscribe(
                        sid,
                        e -> {
                            if ("user_message".equals(e.type())) {
                                entered.countDown();
                                try {
                                    if (!release.await(30, TimeUnit.SECONDS)) {
                                        throw new AssertionError("等待第一条消息释放超时");
                                    }
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new AssertionError(ex);
                                }
                            }
                        })) {
            try {
                say(sid, alice, "昨天成交额");
                assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue();
                var url = "/api/v1/sessions/" + sid + "/messages";
                mvc.perform(json(post(url), alice, q("{'text':'上个月呢'}")))
                        .andExpect(status().isConflict());
            } finally {
                release.countDown();
            }
        }
        assertThat(types(waitTurns(sid, alice, 1))).containsOnlyOnce("user_message", "turn_done");
        say(sid, alice, "上个月呢");
        assertThat(types(waitTurns(sid, alice, 2)))
                .containsExactly(
                        "user_message",
                        "intent",
                        "answer",
                        "turn_done",
                        "user_message",
                        "intent",
                        "answer",
                        "turn_done");
    }

    @Test
    void aSimpleQuestionIsAnsweredOnTheFastPath() throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        say(sid, alice, "上周各大区GMV");
        List<Map<String, Object>> events = waitTurns(sid, alice, 1);
        assertThat(types(events))
                .contains("user_message", "answer", "turn_done")
                .doesNotContain("plan_proposed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]"})
    void emptyDatasetScopeKeepsNormalQuestionRouting(String datasets) throws Exception {
        var alice = token("alice");
        var sid = newSession(alice);
        var message = q("{'text':'上周各大区GMV','datasets':" + datasets + "}");
        mvc.perform(json(post("/api/v1/sessions/" + sid + "/messages"), alice, message))
                .andExpect(status().isAccepted());
        var events = waitTurns(sid, alice, 1);
        assertThat(types(events)).containsExactly("user_message", "intent", "answer", "turn_done");
        var payload = (Map<?, ?>) events.getFirst().get("payload");
        assertThat(payload.containsKey("datasets")).isFalse();
    }

    @Test
    void automaticWeeklyReportRejectsConfirmationWithoutDuplicateEvents() throws Exception {
        String bob = token("bob");
        String sid = newSession(bob);
        say(sid, bob, "上周GMV按渠道生成经营周报");
        var history = waitTurns(sid, bob, 1);
        var proposal =
                history.stream()
                        .filter(e -> "plan_proposed".equals(e.get("type")))
                        .findFirst()
                        .orElseThrow();
        var payload = (Map<?, ?>) proposal.get("payload");
        assertThat(payload.get("requiresConfirmation")).isEqualTo(false);
        assertThat(types(history)).containsOnlyOnce("report", "review", "turn_done");
        String url = "/api/v1/plans/" + payload.get("planId") + "/confirm";
        mvc.perform(json(post(url), bob, "{}")).andExpect(status().isConflict());
        mvc.perform(json(post(url), bob, "{}")).andExpect(status().isConflict());
        assertThat(waitTurns(sid, bob, 1)).hasSize(history.size());
    }

    @Test
    void attributionRunsAutomaticallyAndCanBeAdjustedByOwner() throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        say(sid, alice, "为什么上周华东GMV下滑了");
        List<Map<String, Object>> events = waitTurns(sid, alice, 1);
        Map<String, Object> proposed =
                events.stream()
                        .filter(e -> "plan_proposed".equals(e.get("type")))
                        .findFirst()
                        .orElseThrow();
        String planId =
                proposed.get("payload") instanceof Map<?, ?> p
                        ? String.valueOf(p.get("planId"))
                        : "";
        assertThat(types(events))
                .containsOnlyOnce("report", "review", "turn_done")
                .doesNotContain("plan_confirmed");
        String base = "/api/v1/plans/" + planId;
        String bob = token("bob");
        mvc.perform(as(get(base), bob)).andExpect(status().isForbidden());
        mvc.perform(as(get(base + "/options"), bob)).andExpect(status().isForbidden());
        mvc.perform(as(post(base + "/stop"), bob)).andExpect(status().isForbidden());
        mvc.perform(json(post(base + "/reanalyze"), bob, "{}")).andExpect(status().isForbidden());
        mvc.perform(as(post(base + "/stop"), alice)).andExpect(status().isConflict());
        mvc.perform(json(post(base + "/confirm"), alice, "{}")).andExpect(status().isConflict());
        assertThat(body(as(get(base + "/options"), alice))).contains("province", "channel", "渠道");
        mvc.perform(json(post(base + "/reanalyze"), alice, q("{'dimensions':['unknown']}")))
                .andExpect(status().is4xxClientError());
        String response =
                mvc.perform(json(post(base + "/reanalyze"), alice, q("{'dimensions':['channel']}")))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String next = JsonPath.read(response, "$.planId");
        assertThat(next).isNotEqualTo(planId);
        var after = waitTurns(sid, alice, 2);
        assertThat(types(after)).filteredOn("report"::equals).hasSize(2);
        assertThat(body(as(get("/api/v1/plans/" + next), alice)))
                .contains("drill:channel")
                .doesNotContain("drill:province");
        mvc.perform(json(post("/api/v1/plans/" + next + "/reanalyze"), alice, "{}"))
                .andExpect(status().isAccepted());
        assertThat(types(waitTurns(sid, alice, 3))).filteredOn("review"::equals).hasSize(3);
    }

    @Test
    void stopDuringExecutionPersistsProgressAndAllowsRestart(
            @org.springframework.beans.factory.annotation.Autowired
                    io.staffos.agent.event.SessionEventStore stream)
            throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        var started = new java.util.concurrent.CompletableFuture<String>();
        var release = new java.util.concurrent.CountDownLatch(1);
        // 卡在第一个拆解步骤，避免快速演示数据先执行完毕。
        try (var sub =
                stream.subscribe(
                        sid,
                        event -> {
                            if ("node_started".equals(event.type())
                                    && "drill:province".equals(event.payload().get("node"))) {
                                started.complete((String) event.payload().get("planId"));
                                try {
                                    release.await(15, java.util.concurrent.TimeUnit.SECONDS);
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        })) {
            say(sid, alice, "为什么上周华东GMV下滑了");
            String id = started.get(15, java.util.concurrent.TimeUnit.SECONDS);
            String base = "/api/v1/plans/" + id;
            try {
                mvc.perform(as(post(base + "/stop"), token("bob")))
                        .andExpect(status().isForbidden());
                mvc.perform(as(post(base + "/stop"), alice)).andExpect(status().isNoContent());
                mvc.perform(json(post(base + "/reanalyze"), alice, "{}"))
                        .andExpect(status().isConflict());
            } finally {
                release.countDown();
            }
            var stopped = waitTurns(sid, alice, 1);
            assertThat(types(stopped))
                    .containsOnlyOnce("node_done", "node_abandoned", "turn_done")
                    .doesNotContain("report", "review", "answer");
            assertThat(((Map<?, ?>) stopped.getLast().get("payload")).get("stopped"))
                    .isEqualTo(true);
            mvc.perform(json(post(base + "/reanalyze"), alice, "{}"))
                    .andExpect(status().isAccepted());
            assertThat(types(waitTurns(sid, alice, 2))).containsOnlyOnce("report", "review");
        }
    }

    @Test
    void eventStreamsResumeAfterTheLastEventId() throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        say(sid, alice, "上周各大区GMV");
        List<Map<String, Object>> events = waitTurns(sid, alice, 1);
        long last = ((Number) events.get(events.size() - 1).get("seq")).longValue();

        MvcResult r =
                mvc.perform(
                                as(get("/api/v1/sessions/" + sid + "/events"), alice)
                                        .header("Last-Event-ID", "1"))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        String stream = r.getResponse().getContentAsString();
        assertThat(stream)
                .doesNotContain("id:1\n")
                .contains("id:2\n")
                .contains("id:" + last + "\n");
        assertThat(stream).contains("event:answer");
    }

    @Test
    void sseAsyncDispatchCompletesWithoutAuthExceptionAndDirectRequestsStayProtected()
            throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        mvc.perform(get("/api/v1/sessions/" + sid + "/events"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/error")).andExpect(status().isUnauthorized());
        MvcResult r =
                mvc.perform(as(get("/api/v1/sessions/" + sid + "/events"), alice))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        var ctx = (org.springframework.mock.web.MockAsyncContext) r.getRequest().getAsyncContext();
        var event = new jakarta.servlet.AsyncEvent(ctx, new java.io.IOException("Broken pipe"));
        for (var listener : ctx.getListeners()) {
            listener.onError(event);
        }
        int status =
                mvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .asyncDispatch(r))
                        .andReturn()
                        .getResponse()
                        .getStatus();
        assertThat(status).isNotIn(401, 403);
    }

    @Test
    void sessionsArePrivate() throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        String bob = token("bob");
        mvc.perform(as(get("/api/v1/sessions/" + sid + "/history"), bob))
                .andExpect(status().isForbidden());
        mvc.perform(json(post("/api/v1/sessions/" + sid + "/messages"), bob, q("{'text':'GMV'}")))
                .andExpect(status().isForbidden());
        List<String> mine = JsonPath.read(body(as(get("/api/v1/sessions"), alice)), "$[*].id");
        List<String> bobs = JsonPath.read(body(as(get("/api/v1/sessions"), bob)), "$[*].id");
        assertThat(mine).contains(sid);
        assertThat(bobs).doesNotContain(sid);
    }

    @Test
    void blankMessagesAreRejected() throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        mvc.perform(json(post("/api/v1/sessions/" + sid + "/messages"), alice, q("{'text':''}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void sessionsCanBePinnedRenamedAndDeletedByTheirOwner() throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        String renamed =
                body(
                        json(
                                patch("/api/v1/sessions/" + sid),
                                alice,
                                q("{'title':'华东周报','pinned':true}")));
        assertThat((String) JsonPath.read(renamed, "$.title")).isEqualTo("华东周报");
        assertThat((Boolean) JsonPath.read(renamed, "$.pinned")).isTrue();
        String listed = body(as(get("/api/v1/sessions"), alice));
        assertThat((String) JsonPath.read(listed, "$[0].id")).isEqualTo(sid);

        mvc.perform(json(patch("/api/v1/sessions/" + sid), token("bob"), q("{'pinned':false}")))
                .andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/v1/sessions/" + sid), token("bob")))
                .andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/v1/sessions/" + sid), alice)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/sessions/" + sid + "/history"), alice))
                .andExpect(status().isNotFound());
    }

    @Test
    void aQuestionCanBeLimitedToChosenDatasets() throws Exception {
        String sam = token("sam");
        String sid = newSession(sam);
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                sam,
                                q("{'text':'上周GMV','datasets':['ds_nope']}")))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                sam,
                                q("{'text':'上周GMV','datasets':['ds_inventory']}")))
                .andExpect(status().isAccepted());
        List<Map<String, Object>> events = waitTurns(sid, sam, 1);
        assertThat(types(events)).contains("out_of_scope").doesNotContain("answer");
    }

    @Test
    void discoveryListsAllDatasetsAndRecommendsRelatedMetricsWithoutHardcodedRules()
            throws Exception {
        String sam = token("sam");
        String firstSession = newSession(sam);
        say(firstSession, sam, "有哪些可用的数据集");
        var first = waitTurns(firstSession, sam, 1);
        var listReply =
                first.stream()
                        .filter(e -> "dialogue".equals(e.get("type")))
                        .reduce((a, b) -> b)
                        .orElseThrow();
        assertThat(listReply.get("payload").toString()).contains("交易渠道日汇总", "库存日快照");

        String secondSession = newSession(sam);
        say(secondSession, sam, "我想了解公司的销售情况，有什么数据可以看");
        var second = waitTurns(secondSession, sam, 1);
        var recReply =
                second.stream()
                        .filter(e -> "dialogue".equals(e.get("type")))
                        .reduce((a, b) -> b)
                        .orElseThrow();
        assertThat(recReply.get("payload").toString())
                .contains("建议先了解", "GMV")
                .doesNotContain("期末库存");

        String thirdSession = newSession(sam);
        say(thirdSession, sam, "和GMV相关的指标有哪些");
        var third = waitTurns(thirdSession, sam, 1);
        var relatedReply =
                third.stream()
                        .filter(e -> "dialogue".equals(e.get("type")))
                        .reduce((a, b) -> b)
                        .orElseThrow();
        assertThat(relatedReply.get("payload").toString()).contains("订单数");
    }
}

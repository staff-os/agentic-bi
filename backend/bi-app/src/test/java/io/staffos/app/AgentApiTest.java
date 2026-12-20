package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

/** Conversations through HTTP: fast path, plan confirmation, SSE replay and isolation. */
class AgentApiTest extends ApiTestSupport {

  private String newSession(String token) throws Exception {
    return JsonPath.read(body(json(post("/api/v1/sessions"), token, q("{'title':'测试'}"))), "$.id");
  }

  private void say(String sid, String token, String text) throws Exception {
    mvc.perform(
            json(
                post("/api/v1/sessions/" + sid + "/messages"), token, q("{'text':'" + text + "'}")))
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
  void aSimpleQuestionIsAnsweredOnTheFastPath() throws Exception {
    String alice = token("alice");
    String sid = newSession(alice);
    say(sid, alice, "上周各大区GMV");
    List<Map<String, Object>> events = waitTurns(sid, alice, 1);
    assertThat(types(events))
        .contains("user_message", "answer", "turn_done")
        .doesNotContain("plan_proposed");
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
  void anAttributionQuestionWaitsForConfirmationThenReportsAndReviews() throws Exception {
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
        proposed.get("payload") instanceof Map<?, ?> p ? String.valueOf(p.get("planId")) : "";
    assertThat(types(events)).doesNotContain("report");

    mvc.perform(as(get("/api/v1/plans/" + planId), token("bob"))).andExpect(status().isForbidden());
    mvc.perform(json(post("/api/v1/plans/" + planId + "/confirm"), alice, "{}"))
        .andExpect(status().isAccepted());
    mvc.perform(json(post("/api/v1/plans/" + planId + "/confirm"), alice, "{}"))
        .andExpect(status().isConflict());
    List<Map<String, Object>> after = waitTurns(sid, alice, 2);
    assertThat(types(after)).contains("plan_confirmed", "node_done", "report", "review");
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
                as(get("/api/v1/sessions/" + sid + "/events"), alice).header("Last-Event-ID", "1"))
            .andExpect(request().asyncStarted())
            .andReturn();
    String stream = r.getResponse().getContentAsString();
    assertThat(stream).doesNotContain("id:1\n").contains("id:2\n").contains("id:" + last + "\n");
    assertThat(stream).contains("event:answer");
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
        body(json(patch("/api/v1/sessions/" + sid), alice, q("{'title':'华东周报','pinned':true}")));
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
}

package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Follow-ups, clarification choices, saved questions and feedback through HTTP. */
class QuestionApiTest extends ApiTestSupport {

    private String newSession(String token) throws Exception {
        return JsonPath.read(
                body(json(post("/api/v1/sessions"), token, q("{'title':'追问'}"))), "$.id");
    }

    private void say(String sid, String token, String bodyJson) throws Exception {
        mvc.perform(json(post("/api/v1/sessions/" + sid + "/messages"), token, bodyJson))
                .andExpect(status().isAccepted());
    }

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

    private static Map<String, Object> last(List<Map<String, Object>> events, String type) {
        return events.stream()
                .filter(e -> type.equals(e.get("type")))
                .reduce((a, b) -> b)
                .orElseThrow();
    }

    private static Map<?, ?> payload(Map<String, Object> event) {
        return (Map<?, ?>) event.get("payload");
    }

    @Test
    void followUpsKeepTheContextUnlessAskedFresh() throws Exception {
        String sam = token("sam");
        String sid = newSession(sam);
        say(sid, sam, q("{'text':'上周各大区GMV'}"));
        waitTurns(sid, sam, 1);
        say(sid, sam, q("{'text':'那华南呢'}"));
        Map<?, ?> south = payload(last(waitTurns(sid, sam, 2), "answer"));
        assertThat(south.get("standalone")).isEqualTo("上周华南的GMV");
        assertThat(JsonPath.<List<String>>read(south, "$.followUp.inherited"))
                .contains("GMV", "上周");
        assertThat(JsonPath.<List<String>>read(south, "$.frame.filters.area"))
                .containsExactly("华南");
        assertThat(JsonPath.<List<String>>read(south, "$.conditions[*].label")).contains("大区：华南");
        assertThat(JsonPath.<List<String>>read(south, "$.suggestions")).contains("华南各省份呢");

        say(sid, sam, q("{'text':'那华南呢','fresh':true}"));
        Map<?, ?> clarify = payload(last(waitTurns(sid, sam, 3), "clarification"));
        assertThat(clarify.get("kind")).isEqualTo("append");
        assertThat(clarify.get("original")).isEqualTo("那华南呢");
        assertThat(JsonPath.<List<String>>read(clarify, "$.options[*].label")).contains("订单数");

        say(
                sid,
                sam,
                q(
                        "{'text':'那华南呢','fresh':true,"
                            + "'choice':{'kind':'append','text':'那华南呢','value':'订单数','label':'订单数'}}"));
        List<Map<String, Object>> events = waitTurns(sid, sam, 4);
        assertThat(payload(last(events, "user_message")).get("choice")).isEqualTo("订单数");
        assertThat(payload(last(events, "answer")).get("standalone")).isEqualTo("华南的订单数");

        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                sam,
                                q(
                                        "{'text':'x','choice':{'kind':'guess','text':'x','value':'y','label':'y'}}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aFollowUpStillOnlySeesPermittedRows() throws Exception {
        String alice = token("alice");
        String sid = newSession(alice);
        say(sid, alice, q("{'text':'上周各大区GMV'}"));
        waitTurns(sid, alice, 1);
        say(sid, alice, q("{'text':'那华南呢'}"));
        List<Map<String, Object>> events = waitTurns(sid, alice, 2);
        Map<?, ?> answer = payload(last(events, "answer"));
        // The answer for 华南 is computed under alice's 华东 row policy: no 华南 rows come back.
        assertThat(answer.get("standalone")).isEqualTo("上周华南的GMV");
        assertThat(JsonPath.<List<Object>>read(answer, "$.result.rows"))
                .allSatisfy(row -> assertThat(row.toString()).doesNotContain("华南"));
    }

    @Test
    void answersAreSavedAndRated() throws Exception {
        String sam = token("sam");
        String bob = token("bob");
        String alice = token("alice");
        String sid = newSession(sam);
        say(sid, sam, q("{'text':'上周各大区GMV'}"));
        waitTurns(sid, sam, 1);
        say(sid, sam, q("{'text':'那华南呢'}"));
        Map<String, Object> answer = last(waitTurns(sid, sam, 2), "answer");
        long seq = ((Number) answer.get("seq")).longValue();

        String saved =
                body(
                        json(
                                post("/api/v1/questions/saved"),
                                sam,
                                q("{'sessionId':'" + sid + "','seq':" + seq + "}")));
        assertThat(JsonPath.<String>read(saved, "$.question")).isEqualTo("上周华南的GMV");
        String id = JsonPath.read(saved, "$.id");
        mvc.perform(json(post("/api/v1/questions/saved"), sam, q("{'question':'本月订单数'}")))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/questions/saved"), sam))
                .andExpect(jsonPath("$[0].question").value("本月订单数"))
                .andExpect(jsonPath("$[1].question").value("上周华南的GMV"));
        mvc.perform(as(get("/api/v1/questions/saved"), bob))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(json(post("/api/v1/questions/saved"), sam, q("{}")))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        json(
                                post("/api/v1/questions/saved"),
                                bob,
                                q("{'sessionId':'" + sid + "','seq':" + seq + "}")))
                .andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/v1/questions/saved/" + id), bob))
                .andExpect(status().isNotFound());
        mvc.perform(as(delete("/api/v1/questions/saved/" + id), sam))
                .andExpect(status().isNoContent());

        String feedbackPath = "/api/v1/sessions/" + sid + "/answers/" + seq + "/feedback";
        mvc.perform(
                        json(
                                put(feedbackPath),
                                sam,
                                q("{'rating':'down','reason':'filter','comment':'应只看华东'}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.standalone").value("上周华南的GMV"))
                .andExpect(jsonPath("$.question").value("那华南呢"));
        mvc.perform(json(put(feedbackPath), sam, q("{'rating':'down','reason':'vibes'}")))
                .andExpect(status().isBadRequest());
        mvc.perform(json(put(feedbackPath), bob, q("{'rating':'up'}")))
                .andExpect(status().isForbidden());
        mvc.perform(as(get("/api/v1/questions/feedback?rating=down"), sam))
                .andExpect(jsonPath("$[0].reason").value("filter"))
                .andExpect(jsonPath("$[0].comment").value("应只看华东"))
                .andExpect(jsonPath("$[0].owner").value("sam"));
        mvc.perform(as(get("/api/v1/questions/feedback"), alice)).andExpect(status().isForbidden());
        String audit = body(as(get("/api/v1/audit?limit=200"), token("ada")));
        assertThat(audit).contains("question.save", "question.feedback", "question.unsave");
    }
}

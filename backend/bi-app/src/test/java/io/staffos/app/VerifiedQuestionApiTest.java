package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.agent.VerifiedQuestionService;
import io.staffos.app.intelligence.ImpactService;
import io.staffos.app.store.SharedSemantics;
import io.staffos.common.Scope;
import io.staffos.metrics.MetricService;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.service.CaliberGovernance;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 在独立元数据库中验证跨实例发布，避免口径变更影响其他测试的指标顺序。 */
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:verifiedQuestion;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class VerifiedQuestionApiTest extends ApiTestSupport {
    private static final String ASKED = "上周订单数分布";
    private static final String CORRECTED = "上周各省份的订单数";
    private static final String VERIFIED = "/api/v1/questions/verified";
    @Autowired SharedSemantics semantics;
    @Autowired JdbcClient jdbc;
    @Autowired JsonMapper mapper;
    @Autowired ImpactService impact;
    @Autowired MetricService metrics;
    @Autowired VerifiedQuestionService service;

    private Map<String, Object> ask(String token, String question) throws Exception {
        String sid =
                JsonPath.read(
                        body(json(post("/api/v1/sessions"), token, q("{'title':'问数'}"))), "$.id");
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                token,
                                mapper.writeValueAsString(Map.of("text", question))))
                .andExpect(status().isAccepted());
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            String history = body(as(get("/api/v1/sessions/" + sid + "/history"), token));
            List<Map<String, Object>> answers = list(history, "$[?(@.type == 'answer')]");
            if (!answers.isEmpty()) {
                return answers.get(0);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("No answer to " + question);
    }

    private String source(String token, String question) throws Exception {
        return JsonPath.read(ask(token, question), "$.payload.source");
    }

    private String publishBody(String trial, String... wordings) {
        return mapper.writeValueAsString(
                Map.of(
                        "question",
                        CORRECTED,
                        "query",
                        JsonPath.<String>read(trial, "$.query"),
                        "modelVersion",
                        JsonPath.<Number>read(trial, "$.modelVersion"),
                        "wordings",
                        List.of(wordings)));
    }

    private VerifiedQueryStatus state(SharedSemantics instance, String id) {
        return instance.current().verifiedQuery(id).orElseThrow().status();
    }

    @Test
    void aDownRatingBecomesAVerifiedQuestionOnEveryInstance() throws Exception {
        String sam = token("sam");
        String alice = token("alice");
        var original = semantics.current();
        Map<String, Object> answer = ask(alice, ASKED);
        assertThat(JsonPath.<String>read(answer, "$.payload.source")).isEqualTo("rule");
        String sid = JsonPath.read(answer, "$.sessionId");
        String at = sid + "/" + answer.get("seq");
        String path = "/api/v1/questions/feedback/" + at + "/verified";
        String correction = mapper.writeValueAsString(Map.of("question", CORRECTED));
        mvc.perform(json(post(path + "/preview"), sam, correction))
                .andExpect(status().isNotFound());
        mvc.perform(
                        json(
                                put(
                                        "/api/v1/sessions/"
                                                + sid
                                                + "/answers/"
                                                + answer.get("seq")
                                                + "/feedback"),
                                alice,
                                q("{'rating':'down','reason':'filter','comment':'要分省份'}")))
                .andExpect(status().isOk());

        mvc.perform(json(post(path + "/preview"), alice, correction))
                .andExpect(status().isForbidden());
        mvc.perform(as(get(VERIFIED), alice)).andExpect(status().isForbidden());
        mvc.perform(json(post(path + "/preview"), sam, q("{'question':''}")))
                .andExpect(status().isBadRequest());
        String trial = body(json(post(path + "/preview"), sam, correction));
        assertThat(JsonPath.<Integer>read(trial, "$.result.rowCount")).isEqualTo(7);
        String publish = publishBody(trial, "corrected", "original");
        mvc.perform(json(post(path), alice, publish)).andExpect(status().isForbidden());
        String added = body(json(post(path), sam, publish));
        String id = JsonPath.read(added, "$[1].id");
        try {
            Map<String, Object> hit = ask(alice, ASKED);
            assertThat(JsonPath.<String>read(hit, "$.payload.source")).isEqualTo("verified:" + id);
            assertThat(JsonPath.<List<Object>>read(hit, "$.payload.result.rows").toString())
                    .contains("上海")
                    .doesNotContain("广东");
            String again = body(json(post(path + "/preview"), sam, correction));
            assertThat(JsonPath.<List<String>>read(again, "$.wordings[*].problem"))
                    .containsOnly("已有相同的已验证问句");
            mvc.perform(json(post(path), sam, publishBody(again, "corrected")))
                    .andExpect(status().isConflict());
            staysInTheTenant(id);
            reviewedOnEveryInstance(id, original, sam, alice);
            mvc.perform(as(post(VERIFIED + "/" + id + "/disable"), alice))
                    .andExpect(status().isForbidden());
        } finally {
            for (String each : JsonPath.<List<String>>read(added, "$[*].id")) {
                mvc.perform(as(post(VERIFIED + "/" + each + "/disable"), sam))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("DISABLED"));
            }
        }
        assertThat(source(alice, ASKED)).isEqualTo("rule");
        assertThat(body(as(get("/api/v1/semantic/catalog"), sam))).doesNotContain(ASKED);
        String audit = body(as(get("/api/v1/audit?limit=300"), token("ada")));
        assertThat(audit)
                .contains(
                        "question.verified.preview",
                        "question.verified.publish",
                        "question.verified.review",
                        "question.verified.confirm",
                        "question.verified.disable")
                .doesNotContain(ASKED, CORRECTED);
    }

    /** The words show up for the tenant that added them and nowhere for another one. */
    private void staysInTheTenant(String id) {
        Scope ours = DemoModel.admin("ada");
        Scope theirs = new Scope("t2", "w1", "ada", ours.roles(), Map.of(), 3);
        var target = new ImpactService.ImpactTarget("metric", "order_cnt", 0);
        assertThat(impact.preview(ours, target).items())
                .anyMatch(i -> i.key().equals(id) && ASKED.equals(i.name()));
        assertThat(impact.preview(theirs, target).items()).noneMatch(i -> i.key().equals(id));
        assertThat(metrics.read().detail(ours, "order_cnt").verifiedQuestions()).contains(ASKED);
        assertThat(metrics.read().detail(theirs, "order_cnt").verifiedQuestions())
                .doesNotContain(ASKED, CORRECTED);
        assertThat(service.list(ours)).anyMatch(v -> v.id().equals(id));
        assertThat(service.list(theirs)).noneMatch(v -> v.id().equals(id));
    }

    /** Another instance approves a caliber: this one and a restarted one stop using the entry. */
    private void reviewedOnEveryInstance(
            String id, io.staffos.semantic.model.SemanticModel base, String sam, String alice)
            throws Exception {
        var replica = new SharedSemantics(base, jdbc, mapper);
        replica.start();
        assertThat(state(replica, id)).isEqualTo(VerifiedQueryStatus.ACTIVE);
        assertThat(replica.current().verifiedQuery(id).orElseThrow().tenant()).isEqualTo("t1");
        var governance = new CaliberGovernance(replica, List.of());
        var draft = governance.draftFromDefault("order_cnt", List.of(), "全部订单");
        governance.submit(draft.id());
        governance.approve(draft.id(), DemoModel.admin("ada"));
        semantics.refresh();
        assertThat(state(semantics, id)).isEqualTo(VerifiedQueryStatus.NEEDS_REVIEW);
        assertThat(source(alice, ASKED)).isEqualTo("rule");
        var restarted = new SharedSemantics(base, jdbc, mapper);
        restarted.start();
        assertThat(state(restarted, id)).isEqualTo(VerifiedQueryStatus.NEEDS_REVIEW);

        String review = body(as(post(VERIFIED + "/" + id + "/review"), sam));
        assertThat(JsonPath.<List<String>>read(review, "$.result.lineage.calibers"))
                .containsExactly(draft.id());
        mvc.perform(json(post(VERIFIED + "/" + id + "/confirm"), sam, q("{'modelVersion':1}")))
                .andExpect(status().isConflict());
        mvc.perform(
                        json(
                                post(VERIFIED + "/" + id + "/confirm"),
                                sam,
                                "{\"modelVersion\":"
                                        + JsonPath.<Number>read(review, "$.modelVersion")
                                        + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(source(alice, ASKED)).isEqualTo("verified:" + id);
        restarted.refresh();
        assertThat(state(restarted, id)).isEqualTo(VerifiedQueryStatus.ACTIVE);
    }
}

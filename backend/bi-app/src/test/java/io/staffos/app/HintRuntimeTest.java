package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.agent.AgentService;
import io.staffos.agent.QuestionService;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.config.HintSettings.Mode;
import io.staffos.app.intelligence.HintGovernance;
import io.staffos.app.intelligence.HintGovernance.DraftRequest;
import io.staffos.app.intelligence.HintGovernance.Edit;
import io.staffos.app.intelligence.HintRuntime;
import io.staffos.app.intelligence.HintRuntime.Change;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Hint.Topic;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:hintRuntime;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
            "bi.hints.mode=OFF",
            "BI_PGVECTOR_ENABLED=false",
            "BI_NEO4J_URL="
        })
class HintRuntimeTest extends IsolatedApiTestSupport {
    @Autowired HintRuntime runtime;
    @Autowired HintGovernance governance;
    @Autowired AgentService agent;
    @Autowired QuestionService questions;
    @Autowired SessionEventStore events;
    @Autowired JsonMapper mapper;

    private static Scope actor(String tenant, boolean admin) {
        var s = admin ? DemoModel.admin("ada") : DemoModel.steward("sam");
        return new Scope(tenant, "w1", s.userId(), s.roles(), s.attributes(), s.clearance());
    }

    private SessionEvent ask(Scope s, String session, String text, Turn.Choice choice) {
        agent.ask(session, text, s, new AgentService.Ask(false, choice, List.of(), "rules"));
        return events.after(session, 0).stream()
                .filter(e -> List.of("answer", "clarification", "error").contains(e.type()))
                .reduce((a, b) -> b)
                .orElseThrow();
    }

    private SessionEvent first(Scope s, String text) {
        return ask(s, agent.createSession(s, "验收").id(), text, null);
    }

    @Test
    void switchAndRestoreUseTenantAndExpectedRevision() throws Exception {
        String path = "/api/v1/semantic/hint-mode";
        var request = q("{'revision':0,'mode':'ACTIVE'}");
        var sam = actor("t1", false);
        var before = first(sam, "仓库里还剩多少货").payload();
        // 未启用词义时，没有可执行的追加项应回到编辑，不得提供会再次澄清的按钮。
        assertThat(before).containsEntry("kind", "revise").containsEntry("original", "仓库里还剩多少货");
        mvc.perform(json(put(path), token("sam"), request)).andExpect(status().isForbidden());
        String ada = token("ada");
        mvc.perform(json(put(path), ada, request)).andExpect(status().isOk());
        mvc.perform(json(put(path), ada, request)).andExpect(status().isConflict());
        assertThat(governance.workspace(sam).mode()).isEqualTo(Mode.ACTIVE);
        assertThat(governance.workspace(sam).runtime().canManage()).isFalse();
        assertThat(governance.workspace(sam).runtime().configured()).hasSize(5);
        assertThat(governance.workspace(actor("another", true)).mode()).isEqualTo(Mode.OFF);
        assertThat(governance.workspace(actor("another", true)).runtime().configured()).isEmpty();
        assertThat(first(sam, "仓库里还剩多少货").payload()).containsEntry("kind", "replace");
        mvc.perform(as(post(path + "/rollback?revision=1"), token("sam")))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(path + "/rollback?revision=1"), ada)).andExpect(status().isOk());
        mvc.perform(as(post(path + "/rollback?revision=1"), ada)).andExpect(status().isConflict());
        assertThat(governance.workspace(sam).mode()).isEqualTo(Mode.OFF);
        assertThat(first(sam, "仓库里还剩多少货").payload()).isEqualTo(before);
    }

    @Test
    void concurrentChangesHaveOneWinner() throws Exception {
        var admin = actor("race", true);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var futures =
                    List.of(Mode.ACTIVE, Mode.SHADOW).stream()
                            .map(mode ->
                                    pool.submit(() -> {
                                        try {
                                            runtime.update(admin, new Change(0L, mode));
                                            return 1;
                                        } catch (BiException ex) {
                                            assertThat(ex.code().httpStatus()).isEqualTo(409);
                                            return 0;
                                        }
                                    }))
                            .toList();
            assertThat(futures.getFirst().get() + futures.getLast().get()).isOne();
        }
        assertThat(runtime.rollback(admin, 1).mode()).isEqualTo(Mode.OFF);
    }

    private Edit refund(Topic topic) {
        return new Edit(
                "",
                "销售退回",
                "refund_amount",
                "按发起退款日统计",
                "售后规范",
                List.of("销退金"),
                List.of("本月销退金", "上周各渠道退给顾客多少钱"),
                List.of("本月销退金件数"),
                true,
                topic);
    }

    @Test
    void governedTopicDrivesRealChoicesAndFeedback() {
        var s = actor("sales", false);
        var admin = actor("sales", true);
        assertThatThrownBy(() ->
                        governance.save(
                                s, null, new DraftRequest("bad-topic", 0, 0, refund(Topic.STOCK))))
                .isInstanceOf(BiException.class);
        var p =
                governance.save(
                        s, null, new DraftRequest("good-topic", 0, 0, refund(Topic.REFUND)));
        var check = governance.evaluate(s, p.id(), 1);
        assertThat(check.passed()).as(check.samples().toString()).isTrue();
        governance.review(
                admin,
                p.id(),
                new HintGovernance.HintReviewRequest(2, check.id(), "核对通过", false),
                true);
        var entry = governance.workspace(s).active().concepts().getFirst();
        assertThat(entry.domain()).isEqualTo("trade");
        assertThat(entry.topic()).isEqualTo(Topic.REFUND);
        String q = "昨天各大区退给买家多少元";
        var old = first(s, q);
        assertThat(governance.workspace(s).runtime().counts()).isEmpty();
        runtime.update(admin, new Change(0L, Mode.SHADOW));
        var shadow = first(s, q);
        assertThat(shadow.payload()).isEqualTo(old.payload());
        runtime.update(admin, new Change(1L, Mode.ACTIVE));
        var shown = first(s, q);
        assertThat(shown.payload()).containsEntry("kind", "replace");
        var selected = mapper.valueToTree(shown.payload()).path("options").get(0);
        var choice =
                new Turn.Choice(
                        "replace",
                        (String) shown.payload().get("text"),
                        selected.path("value").asString(),
                        selected.path("label").asString());
        var unrelated = first(s, q);
        var unrelatedResult = ask(s, unrelated.sessionId(), "上周各大区退给买家多少元", choice);
        assertThat(unrelatedResult.type()).isEqualTo("answer");
        assertThat(governance.workspace(s).runtime().counts().getFirst().adopted()).isZero();
        agent.deleteSession(unrelated.sessionId(), s);
        var result = ask(s, shown.sessionId(), q, choice);
        assertThat(result.type()).isEqualTo("answer");
        assertThat(
                        mapper.valueToTree(result.payload())
                                .path("query")
                                .path("metrics")
                                .get(0)
                                .path("metric")
                                .asString())
                .isEqualTo("refund_amount");
        questions.rate(s, shown.sessionId(), result.seq(), "down", "metric", "需核对口径");
        var stats = governance.workspace(s).runtime().counts();
        assertThat(stats)
                .containsExactly(
                        new HintRuntime.Counts(Mode.ACTIVE, 1, 1, 1, 1, 1, 1, 1),
                        new HintRuntime.Counts(Mode.SHADOW, 1, 1, 1, 1, 0, 0, 0));
        assertThat(governance.workspace(actor("isolated", true)).runtime().counts()).isEmpty();
        questions.rate(s, shown.sessionId(), result.seq(), "up", null, null);
        assertThat(governance.workspace(s).runtime().counts().getFirst().disputed()).isZero();
        agent.deleteSession(shown.sessionId(), s);
        agent.deleteSession(shadow.sessionId(), s);
        agent.deleteSession(old.sessionId(), s);
        assertThat(governance.workspace(s).runtime().counts()).isEmpty();
        assertThat(runtime.rollback(admin, 2).mode()).isEqualTo(Mode.SHADOW);
        assertThat(governance.workspace(s).version()).isOne();
    }
}

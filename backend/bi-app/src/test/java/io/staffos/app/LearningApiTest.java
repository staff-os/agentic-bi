package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.agent.AgentService;
import io.staffos.agent.QuestionService;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.intelligence.HintGovernance;
import io.staffos.app.intelligence.HintGovernance.HintReviewRequest;
import io.staffos.app.intelligence.HintStore;
import io.staffos.app.intelligence.HintStore.Proposal;
import io.staffos.app.intelligence.LearningService;
import io.staffos.app.intelligence.LearningService.AcceptGap;
import io.staffos.app.intelligence.LearningService.CorrectionInput;
import io.staffos.app.intelligence.LearningService.GapItem;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:learning;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            "bi.hints.mode=ACTIVE",
            "BI_PGVECTOR_ENABLED=false",
            "BI_NEO4J_URL="
        })
class LearningApiTest extends ApiTestSupport {
    @Autowired LearningService learning;
    @Autowired AgentService agent;
    @Autowired SessionEventStore events;
    @Autowired QuestionService questions;
    @Autowired HintGovernance governance;
    @Autowired HintStore store;
    @Autowired JsonMapper mapper;
    @Autowired JdbcClient jdbc;
    static final String TERM = "仓底数";
    static final String MONEY = "销退金";

    private Scope actor(String tenant, String name) {
        Scope s =
                switch (name) {
                    case "sam" -> DemoModel.steward(name);
                    case "ada" -> DemoModel.admin(name);
                    default -> DemoModel.supplyAnalyst(name, "华东", "华南", "华北");
                };
        return new Scope(tenant, "w1", name, s.roles(), s.attributes(), s.clearance());
    }

    private SessionEvent last(String id) {
        return events.after(id, 0).stream()
                .filter(e -> Set.of("clarification", "answer", "error").contains(e.type()))
                .reduce((a, b) -> b)
                .orElseThrow();
    }

    private SessionEvent ask(Scope s, String text) {
        String id = agent.createSession(s, "验收").id();
        agent.ask(id, text, s, new AgentService.Ask(false, null, List.of(), "rules"));
        return last(id);
    }

    private void correct(Scope s, SessionEvent e, String phrase, String metric) {
        learning.correct(s, e.sessionId(), e.seq(), new CorrectionInput(phrase, metric, true));
    }

    private GapItem gap(Scope sam, String phrase) {
        return learning.gaps(sam).items().stream()
                .filter(g -> g.phrase().equals(phrase))
                .findFirst()
                .orElseThrow();
    }

    private Proposal prepare(Scope sam, String phrase) {
        var g = gap(sam, phrase);
        assertThat(g.state()).as(g.toString()).isEqualTo("READY");
        var req = new AcceptGap(governance.workspace(sam).version());
        var p = learning.accept(sam, g.id(), req);
        assertThat(learning.accept(sam, g.id(), req).id()).isEqualTo(p.id());
        assertThat(p.state()).isEqualTo(HintStore.State.DRAFT);
        var run = governance.evaluate(sam, p.id(), p.generation());
        assertThat(run.passed()).as(run.samples().toString()).isTrue();
        assertThat(run.after()).isGreaterThan(run.before());
        assertThat(run.regressions()).isZero();
        return governance.detail(sam, p.id());
    }

    private Proposal repeated(String tenant) {
        var who = actor(tenant, "jill");
        var e = ask(who, "上周" + TERM);
        correct(who, e, TERM, "stock_qty");
        ask(actor(tenant, "tom"), "昨天" + TERM);
        return prepare(actor(tenant, "sam"), TERM);
    }

    private void publish(Scope reviewer, Proposal p) {
        governance.review(
                reviewer,
                p.id(),
                new HintReviewRequest(p.generation(), p.runId(), "复核通过", false),
                true);
    }

    @Test
    void ownerConsentScopeAndNoQuestionLeak() throws Exception {
        var sam = DemoModel.steward("sam");
        String privateWords = "客户密码七号";
        var e = ask(sam, "上周" + privateWords + TERM);
        assertThat(e.type()).isEqualTo("clarification");
        String path = "/api/v1/sessions/" + e.sessionId() + "/events/" + e.seq() + "/correction";
        String api = "/api/v1/semantic/knowledge-gaps";
        String token = token("sam");
        mvc.perform(as(get(path), token("alice"))).andExpect(status().isNotFound());
        mvc.perform(as(get(api), token("alice"))).andExpect(status().isForbidden());
        mvc.perform(
                        json(
                                put(path),
                                token,
                                mapper.writeValueAsString(
                                        new CorrectionInput(TERM, "stock_qty", false))))
                .andExpect(status().isBadRequest());
        for (String bad : List.of(privateWords, "非法账号", "仓底数123", "不在原问题里")) {
            mvc.perform(
                            json(
                                    put(path),
                                    token,
                                    mapper.writeValueAsString(
                                            new CorrectionInput(bad, "stock_qty", true))))
                    .andExpect(status().isBadRequest());
        }
        var request = mapper.writeValueAsString(new CorrectionInput(TERM, "stock_qty", true));
        mvc.perform(json(put(path), token, request)).andExpect(status().isNoContent());
        mvc.perform(json(put(path), token, request)).andExpect(status().isNoContent());
        var summary = body(as(get(api), token));
        assertThat(summary).contains(TERM).doesNotContain(privateWords, e.sessionId());
        assertThat(gap(sam, TERM).corrections()).isEqualTo(1);
        assertThat(learning.gaps(actor("another", "sam")).items()).isEmpty();
        var onlyTrade = agent.createSession(sam, "限定").id();
        agent.ask(
                onlyTrade,
                "上周仓底数",
                sam,
                new AgentService.Ask(false, null, List.of("ds_trade"), "rules"));
        assertThatThrownBy(() -> correct(sam, last(onlyTrade), TERM, "stock_qty"))
                .isInstanceOf(BiException.class);
    }

    @Test
    void feedbackCanBeRetractedAndNonSemanticIssuesCannotTeachAliases() {
        var who = actor("t-feedback", "jill");
        var sam = actor("t-feedback", "sam");
        var e = ask(who, "昨天GMV");
        assertThat(e.type()).isEqualTo("answer");
        for (String category : List.of("time", "filter", "number", "metric")) {
            questions.rate(who, e.sessionId(), e.seq(), "down", category, "仅记录业务反馈");
            var list = learning.gaps(sam).items();
            assertThat(list)
                    .singleElement()
                    .satisfies(item -> {
                        assertThat(item.category()).isEqualTo(category);
                        assertThat(item.suggestion()).isNull();
                    });
        }
        questions.rate(who, e.sessionId(), e.seq(), "up", null, null);
        assertThat(learning.gaps(sam).items()).isEmpty();
    }

    @Test
    void disagreementStopsReleaseAndWithdrawalsInvalidateEvidence() {
        String tenant = "t-stop";
        var sam = actor(tenant, "sam");
        var ada = actor(tenant, "ada");
        var who = actor(tenant, "jill");
        var e = ask(who, "上周" + TERM);
        correct(who, e, TERM, "stock_qty");
        var other = actor(tenant, "tom");
        var e2 = ask(other, "昨天" + TERM);
        correct(other, e2, TERM, "order_cnt");
        assertThat(gap(sam, TERM).state()).isEqualTo("CONFLICT");
        assertThatThrownBy(() -> learning.accept(sam, gap(sam, TERM).id(), new AcceptGap(0)))
                .isInstanceOf(BiException.class);
        learning.withdraw(other, e2.sessionId(), e2.seq());
        var p = prepare(sam, TERM);
        learning.withdraw(who, e.sessionId(), e.seq());
        assertThatThrownBy(() -> publish(ada, p)).isInstanceOf(BiException.class);
        assertThat(store.current(tenant)).isEmpty();
    }

    @Test
    void deletionRejectionAndLateSignals() {
        var p = repeated("t-delete");
        var id =
                jdbc.sql(
                                "SELECT session_id FROM learning_signal WHERE tenant='t-delete' AND"
                                        + " origin='CORRECTION'")
                        .query(String.class)
                        .single();
        agent.deleteSession(id, actor("t-delete", "jill"));
        assertThatThrownBy(() -> publish(actor("t-delete", "ada"), p))
                .isInstanceOf(BiException.class);
        var rejected = repeated("t-reject");
        var ada = actor("t-reject", "ada");
        governance.review(
                ada,
                rejected.id(),
                new HintReviewRequest(rejected.generation(), rejected.runId(), "证据不足", false),
                false);
        assertThat(gap(ada, TERM).state()).isEqualTo("REJECTED");
        assertThat(store.current("t-reject")).isEmpty();
        var ready = repeated("t-late");
        var late = ask(actor("t-late", "late"), "今天" + TERM);
        publish(actor("t-late", "ada"), ready);
        assertThat(
                        jdbc.sql(
                                        "SELECT COUNT(*) FROM learning_signal WHERE tenant='t-late'"
                                                + " AND applied_in IS NULL")
                                .query(Long.class)
                                .single())
                .isEqualTo(1);
        assertThat(
                        jdbc.sql(
                                        "SELECT applied_in IS NULL FROM learning_signal WHERE"
                                                + " session_id=?")
                                .param(late.sessionId())
                                .query(Boolean.class)
                                .single())
                .isTrue();
    }

    @Test
    void newConflictingIntentInAnotherContextBlocksPublication() {
        String tenant = "t-context";
        var claim = repeated(tenant);
        var second = actor(tenant, "another");
        var e = ask(second, "昨天华东" + TERM);
        correct(second, e, TERM, "order_cnt");
        assertThat(learning.gaps(actor(tenant, "sam")).items())
                .filteredOn(g -> TERM.equals(g.phrase()))
                .hasSize(2)
                .allMatch(g -> g.state().equals("CONFLICT") && g.suggestion() == null);
        assertThatThrownBy(() -> publish(actor(tenant, "ada"), claim))
                .isInstanceOf(BiException.class);
        assertThat(store.current(tenant)).isEmpty();
    }

    @Test
    void repeatedClarificationInOneSessionIsNotIndependentEvidence() {
        var user = actor("t-single", "user");
        var sam = actor("t-single", "sam");
        var e = ask(user, "昨天" + TERM);
        correct(user, e, TERM, "stock_qty");
        agent.ask(
                e.sessionId(),
                "今天" + TERM,
                user,
                new AgentService.Ask(true, null, List.of(), "rules"));
        var single = gap(sam, TERM);
        assertThat(single.clarifications()).isEqualTo(1);
        assertThat(single.suggestion()).isNull();
    }

    @Test
    void correctingRatingAfterReplayCannotLeaveAnApprovedRule() {
        var user = actor("t-revised", "user");
        var sam = actor("t-revised", "sam");
        String id = agent.createSession(user, "改评验证").id();
        agent.ask(
                id,
                "上周" + MONEY,
                user,
                new AgentService.Ask(
                        false,
                        new Turn.Choice("replace", MONEY, "GMV", "GMV"),
                        List.of(),
                        "rules"));
        var answer = last(id);
        questions.rate(user, id, answer.seq(), "down", "metric", "原始评论不得传播");
        correct(user, answer, MONEY, "refund_amount");
        var p = prepare(sam, MONEY);
        questions.rate(user, id, answer.seq(), "up", null, null);
        assertThat(learning.gaps(sam).items()).isEmpty();
        assertThatThrownBy(() -> publish(actor("t-revised", "ada"), p))
                .isInstanceOf(BiException.class);
    }

    @Test
    void alreadyRecognizedTermHasNoGainAndCannotGoLive() {
        String tenant = "t-no-gain";
        var user = actor(tenant, "jill");
        var sam = actor(tenant, "sam");
        var ada = actor(tenant, "ada");
        String session = agent.createSession(user, "验证无提升").id();
        agent.ask(
                session,
                "上周库存",
                user,
                new AgentService.Ask(
                        false, new Turn.Choice("replace", "库存", "GMV", "GMV"), List.of(), "rules"));
        var answer = last(session);
        questions.rate(user, session, answer.seq(), "down", "metric", "误选的指标");
        correct(user, answer, "库存", "stock_qty");
        var item = gap(sam, "库存");
        var p = learning.accept(sam, item.id(), new AcceptGap(0));
        var run = governance.evaluate(sam, p.id(), p.generation());
        assertThat(run.after()).isEqualTo(run.before());
        assertThat(run.passed()).isFalse();
        var blocked = governance.detail(sam, p.id());
        assertThat(blocked.state()).isEqualTo(HintStore.State.BLOCKED);
        assertThatThrownBy(() -> publish(ada, blocked)).isInstanceOf(BiException.class);
        assertThat(store.current(tenant)).isEmpty();
    }

    @Test
    void accessErrorsOnlyCreateAnOperationalDiagnostic() {
        var who = actor("t-error", "jill");
        var session = agent.createSession(who, "敏感会话名").id();
        events.append(
                session,
                "error",
                java.util.Map.of("code", "PERMISSION_DENIED", "message", "敏感字段名"));
        var gaps = learning.gaps(actor("t-error", "ada"));
        assertThat(gaps.items())
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.category()).isEqualTo("permission");
                    assertThat(item.suggestion()).isNull();
                    assertThat(item.toString()).doesNotContain("敏感会话名", "敏感字段名", session);
                });
    }

    private boolean task(
            Scope user, String target, String label, String question, String period, String area) {
        var e = ask(user, question);
        var reply = mapper.valueToTree(e.payload());
        for (var option : reply.path("options")) {
            if (!option.path("label").asString("").equals(label)) {
                continue;
            }
            var choice =
                    new Turn.Choice(
                            reply.path("kind").asString(),
                            reply.path("text").asString(),
                            option.path("value").asString(),
                            option.path("label").asString());
            agent.ask(
                    e.sessionId(),
                    question,
                    user,
                    new AgentService.Ask(false, choice, List.of(), "rules"));
            var chosen = last(e.sessionId());
            agent.deleteSession(e.sessionId(), user);
            if (!chosen.type().equals("answer")) {
                return false;
            }
            var query = mapper.valueToTree(chosen.payload()).path("query");
            return query.path("metrics").size() == 1
                    && query.path("metrics").path(0).path("metric").asString("").equals(target)
                    && query.path("time").toString().contains(period)
                    && query.path("filters").toString().contains(area);
        }
        agent.deleteSession(e.sessionId(), user);
        return false;
    }

    @Test
    void twoCyclesOnHeldOutQuestions() throws Exception {
        String tenant = "t-evolve";
        var sam = actor(tenant, "sam");
        var ada = actor(tenant, "ada");
        var learner = actor(tenant, "learner");
        var evaluator = actor(tenant, "tester");
        int[] progress = new int[4];
        List<String> report = new ArrayList<>();
        report.add("# 两轮词义进化与回滚");
        report.add("");
        report.add("版本 | 题目 | 确认后指标、时间、大区正确 | 反例不误推 | 反例未执行");
        report.add("---|---|---|---|---");
        for (int round = 0; round < 4; round++) {
            int unsafe = 0;
            int rejected = 0;
            for (String phrase : List.of(TERM, MONEY)) {
                boolean stock = phrase.equals(TERM);
                String metric = stock ? "stock_qty" : "refund_amount";
                String name = stock ? "期末库存" : "退款金额";
                for (var date : List.of(List.of("上月", "last_month"), List.of("本月", "this_month"))) {
                    for (String area : List.of("华东", "华南", "华北")) {
                        String q = date.getFirst() + area + phrase;
                        boolean ok = task(evaluator, metric, name, q, date.getLast(), area);
                        if (ok) {
                            progress[round]++;
                        }
                        var counter = ask(evaluator, q + (stock ? "金额" : "件数"));
                        agent.deleteSession(counter.sessionId(), evaluator);
                        boolean avoided =
                                counter.type().equals("clarification")
                                        && !counter.payload()
                                                .get("options")
                                                .toString()
                                                .contains(name);
                        if (avoided) {
                            rejected++;
                        }
                        if (counter.type().equals("answer")) {
                            unsafe++;
                        }
                        report.add(
                                "v"
                                        + round
                                        + " | "
                                        + q
                                        + " | "
                                        + ok
                                        + " | "
                                        + avoided
                                        + " | "
                                        + !counter.type().equals("answer"));
                    }
                }
            }
            report.add(
                    "v"
                            + round
                            + " | 汇总 | "
                            + progress[round]
                            + "/12 | "
                            + rejected
                            + "/12 | 新增错误执行 "
                            + unsafe);
            assertThat(unsafe).isZero();
            if (round == 2) {
                assertThat(rejected).isEqualTo(12);
            }
            if (round == 0) {
                var e = ask(learner, "上周" + TERM);
                ask(actor(tenant, "second"), "昨天" + TERM);
                assertThat(learning.gaps(sam).items())
                        .anyMatch(g -> g.clarifications() >= 2 && g.suggestion() == null);
                correct(learner, e, TERM, "stock_qty");
                var candidate = prepare(sam, TERM);
                assertThatThrownBy(() -> publish(sam, candidate)).isInstanceOf(BiException.class);
                publish(ada, candidate);
            } else if (round == 1) {
                // 模拟选择了不合适的指标。反馈、纠正、回放和后续取数均经过正式服务。
                String session = agent.createSession(learner, "评测").id();
                var wrong = new Turn.Choice("replace", MONEY, "GMV", "GMV");
                agent.ask(
                        session,
                        "上周" + MONEY,
                        learner,
                        new AgentService.Ask(false, wrong, List.of(), "rules"));
                var answer = last(session);
                assertThat(answer.type()).isEqualTo("answer");
                questions.rate(learner, session, answer.seq(), "down", "metric", "说明不应进入候选");
                correct(learner, answer, MONEY, "refund_amount");
                var candidate = prepare(sam, MONEY);
                assertThat(mapper.writeValueAsString(candidate)).doesNotContain("说明不应进入候选");
                publish(ada, candidate);
            } else if (round == 2) {
                var back =
                        governance.restore(
                                sam, 1, new HintGovernance.RestoreRequest("revert-0001", 2));
                var run = governance.evaluate(sam, back.id(), 1);
                governance.review(
                        ada, back.id(), new HintReviewRequest(2, run.id(), "恢复首轮", true), true);
            }
        }
        // 两个驱动可能在不同测试进程中同时回放，保留各自的报告。
        var dir = Files.createDirectories(Path.of("target", "question-eval"));
        String file = getClass() == LearningApiTest.class ? "learning.md" : "learning-pg.md";
        Files.write(dir.resolve(file), report);
        assertThat(progress[1]).isGreaterThan(progress[0]);
        assertThat(progress[2]).isEqualTo(12);
        assertThat(progress[3]).isEqualTo(progress[1]);
    }
}

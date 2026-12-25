package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.VerifiedQuestionService.VerifiedDraft;
import io.staffos.agent.VerifiedQuestionService.VerifiedQuestion;
import io.staffos.agent.VerifiedQuestionService.VerifiedTrial;
import io.staffos.agent.VerifiedQuestionService.VerifiedWording;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.memory.InMemoryQuestionMemory;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.service.CaliberGovernance;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class VerifiedQuestionServiceTest {
    private final AgentFixture f = new AgentFixture();
    private final InMemoryQuestionMemory memory = new InMemoryQuestionMemory();
    private final QuestionService questions =
            new QuestionService(f.agent, f.events, memory, memory, f.clock);
    private final VerifiedQuestionService service = service(f.rules);
    private final Scope sam = DemoModel.steward("sam");
    private final Scope bob = DemoModel.analyst("bob", "华南");
    private final Scope other =
            new Scope("t2", "w1", "eve", sam.roles(), sam.attributes(), sam.clearance());

    private record Complaint(String sessionId, long seq) {}

    private VerifiedQuestionService service(QuestionParser parser) {
        return new VerifiedQuestionService(
                f.semantics,
                f.queries,
                parser,
                new IntentRouter(f.skills),
                memory,
                f.events,
                f.clock);
    }

    private Map<String, Object> ask(Scope who, String sid, String message) {
        f.agent.ask(sid, message, who);
        return answer(sid).payload();
    }

    private SessionEvent answer(String sid) {
        return f.events.after(sid, 0).stream()
                .filter(e -> e.type().equals(EventType.ANSWER))
                .reduce((a, b) -> b)
                .orElseThrow();
    }

    /** Bob asks the messages in one conversation and rates the last answer down. */
    private Complaint complaint(String... messages) {
        String sid = f.agent.createSession(bob, "问数").id();
        for (String m : messages) {
            ask(bob, sid, m);
        }
        long seq = answer(sid).seq();
        questions.rate(bob, sid, seq, "down", "filter", null);
        return new Complaint(sid, seq);
    }

    private VerifiedTrial preview(Complaint c, String corrected) {
        return service.preview(sam, c.sessionId(), c.seq(), corrected);
    }

    private List<VerifiedQuestion> publish(Complaint c, VerifiedTrial t, String... wordings) {
        return service.publish(
                sam,
                c.sessionId(),
                c.seq(),
                new VerifiedDraft(t.question(), t.query(), t.modelVersion(), List.of(wordings)));
    }

    private static void refused(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BiException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    private Object source(Scope who, String question) {
        return ask(who, f.agent.createSession(who, "再问").id(), question).get("source");
    }

    @Test
    void aVerifiedQuestionIsUsedEvenWhenTheRulesCannotExpressIt() {
        for (var item :
                Map.of(
                                "国庆期间的GMV",
                                "\"time\":{\"range\":{\"start\":\"2026-10-01\",\"end\":\"2026-10-07\"}}",
                                "上周线上的GMV",
                                "\"filters\":{\"field\":\"channel\",\"op\":\"ne\",\"value\":\"线下\"},\"time\":{\"range\":\"last_week\"}",
                                "上周各城市的GMV",
                                "\"dimensions\":[\"province\"],\"time\":{\"range\":\"last_week\"}")
                        .entrySet()) {
            String question = item.getKey();
            assertThat(f.rules.parse(question, f.semantics.current(), sam))
                    .isInstanceOf(ParseOutcome.Clarify.class);
            var query =
                    f.queries
                            .parser()
                            .parse(
                                    "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],"
                                            + item.getValue()
                                            + "}");
            QuestionParser model =
                    (q, m, s) ->
                            new ParseOutcome.Understood(
                                    query, QuestionFrame.fromQuery(query, List.of()), "model");
            Complaint c = complaint("上周GMV分布");
            VerifiedTrial t = service(model).preview(sam, c.sessionId(), c.seq(), question);
            assertThat(t.wordings()).contains(new VerifiedWording("corrected", question, null));
            VerifiedQuestion added = publish(c, t, "corrected").getFirst();
            assertThat(source(bob, question)).as(question).isEqualTo("verified:" + added.id());

            service.disable(sam, added.id());
            assertThat(f.rules.parse(question, f.semantics.current(), bob))
                    .as(question)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
    }

    @Test
    void aCorrectedQuestionIsTriedPublishedAndHitWithTheAskersPermissions() {
        Complaint c = complaint("上周GMV分布");
        long before = f.semantics.current().version();
        VerifiedTrial t = preview(c, " 上周各省份的GMV ");
        assertThat(f.semantics.current().version()).isEqualTo(before);
        assertThat(t.conditions()).containsExactly("GMV", "上周", "按省份拆分");
        assertThat(t.notes()).isEmpty();
        assertThat(t.result().rowCount()).isEqualTo(7);
        assertThat(t.wordings())
                .containsExactly(
                        new VerifiedWording("corrected", "上周各省份的GMV", null),
                        new VerifiedWording("original", "上周GMV分布", null));

        List<VerifiedQuestion> added = publish(c, t, "corrected", "original");
        assertThat(added)
                .extracting(VerifiedQuestion::question)
                .containsExactly("上周各省份的GMV", "上周GMV分布");
        assertThat(added)
                .allSatisfy(q -> {
                    assertThat(q.status()).isEqualTo(VerifiedQueryStatus.ACTIVE);
                    assertThat(q.metrics()).containsExactly("GMV");
                    assertThat(q.verifiedBy()).isEqualTo("sam");
                    assertThat(q.shared()).isFalse();
                });

        // The wrong answer is gone, and bob still only gets the rows he may see.
        Map<String, Object> again = ask(bob, f.agent.createSession(bob, "再问").id(), "上周 gmv 分布？");
        assertThat(again.get("source")).isEqualTo("verified:" + added.get(1).id());
        assertThat(again.get("result").toString()).contains("广东").doesNotContain("上海");
        // Another tenant neither hits nor sees it.
        assertThat(source(other, "上周GMV分布")).isEqualTo("rule");
        assertThat(service.list(other)).allMatch(VerifiedQuestion::shared);
        assertThat(service.list(sam).get(0).shared()).isFalse();
    }

    @Test
    void onlyStewardsOfTheTenantWorkOnADownRating() {
        Complaint c = complaint("上周GMV分布");
        refused(ErrorCode.PERMISSION_DENIED, () -> service.list(bob));
        refused(
                ErrorCode.PERMISSION_DENIED,
                () -> service.preview(bob, c.sessionId(), c.seq(), "上周各省份的GMV"));
        refused(
                ErrorCode.NOT_FOUND,
                () -> service.preview(other, c.sessionId(), c.seq(), "上周各省份的GMV"));
        VerifiedTrial t = preview(c, "上周各省份的GMV");
        String id = publish(c, t, "corrected").get(0).id();
        refused(ErrorCode.PERMISSION_DENIED, () -> service.disable(bob, id));
        refused(ErrorCode.NOT_FOUND, () -> service.disable(other, id));
        refused(ErrorCode.NOT_FOUND, () -> service.review(other, id));
        refused(ErrorCode.CONFLICT, () -> service.disable(sam, "vq_channel_gmv_last_week"));
        questions.rate(bob, c.sessionId(), c.seq(), "up", null, null);
        refused(ErrorCode.NOT_FOUND, () -> preview(c, "上周各省份的GMV"));
    }

    @Test
    void duplicatesAreRefusedWithinTheTenantOnly() {
        Complaint c = complaint("上周GMV分布");
        VerifiedTrial shared = preview(c, "上周各渠道的GMV");
        assertThat(shared.wordings().get(0).problem()).contains("已有相同");
        assertThat(shared.wordings().get(1).problem()).isNull();
        refused(ErrorCode.CONFLICT, () -> publish(c, shared, "corrected"));
        // Both or none: the original is not published next to a refused one.
        refused(ErrorCode.CONFLICT, () -> publish(c, shared, "original", "corrected"));
        assertThat(source(bob, "上周GMV分布")).isEqualTo("rule");
        publish(c, shared, "original");
        VerifiedTrial again = preview(c, "上周各省份的GMV");
        assertThat(again.wordings().get(1).problem()).contains("已有相同");
        refused(ErrorCode.CONFLICT, () -> publish(c, again, "original"));

        // The other tenant has the same words free, and is not told about ours.
        String sid = f.agent.createSession(other, "问数").id();
        ask(other, sid, "上周GMV分布");
        long seq = answer(sid).seq();
        questions.rate(other, sid, seq, "down", null, null);
        assertThat(service.preview(other, sid, seq, "上周各省份的GMV").wordings())
                .allMatch(w -> w.problem() == null);
    }

    @Test
    void wordsThatWouldNotHitAreNotPublished() {
        Complaint followUp = complaint("上周各大区GMV", "按省份拆开");
        VerifiedTrial t = preview(followUp, "上周各省份的GMV");
        assertThat(t.wordings().get(1).problem()).contains("追问");
        refused(ErrorCode.INVALID_REQUEST, () -> publish(followUp, t, "original"));
        refused(ErrorCode.INVALID_REQUEST, () -> publish(followUp, t));
        refused(ErrorCode.INVALID_REQUEST, () -> publish(followUp, t, "other"));

        Complaint c = complaint("上周GMV分布");
        assertThat(preview(c, "只看上周各省份的GMV").wordings().get(0).problem()).contains("追问用词");
        assertThatThrownBy(() -> preview(c, "上周怎么样")).hasMessageContaining("还不够明确");
        assertThatThrownBy(() -> preview(c, "上周GMV为什么下降")).hasMessageContaining("归因");
        assertThatThrownBy(() -> preview(c, "上周各渠道的期末库存")).hasMessageContaining("没有「渠道」维度");
        refused(ErrorCode.INVALID_REQUEST, () -> preview(c, " "));
        f.agent.deleteSession(c.sessionId(), bob);
        assertThat(preview(c, "上周各省份的GMV").wordings().get(1).problem()).contains("原会话已删除");
    }

    @Test
    void publishingChecksTheQueryAgainAndRefusesAStaleTrial() {
        Complaint c = complaint("上周GMV分布");
        VerifiedTrial t = preview(c, "上周各省份的GMV");
        refused(
                ErrorCode.UNKNOWN_FIELD,
                () ->
                        service.publish(
                                sam,
                                c.sessionId(),
                                c.seq(),
                                new VerifiedDraft(
                                        t.question(),
                                        "{\"version\":\"semq/v1\",\"metrics\":[\"nope\"]}",
                                        t.modelVersion(),
                                        List.of("corrected"))));
        f.semantics.update(b -> b);
        refused(ErrorCode.CONFLICT, () -> publish(c, t, "corrected"));
        publish(c, preview(c, "上周各省份的GMV"), "corrected");
    }

    @Test
    void aCaliberChangeSendsItToReviewUntilAStewardConfirms() {
        Complaint c = complaint("上周GMV分布");
        String id = publish(c, preview(c, "上周各省份的GMV"), "original").get(0).id();
        var governance = new CaliberGovernance(f.semantics, List.of());
        var draft = governance.draftFromDefault("gmv", List.of(), "全量口径");
        governance.submit(draft.id());
        governance.approve(draft.id(), sam);
        assertThat(service.list(sam).get(0).status()).isEqualTo(VerifiedQueryStatus.NEEDS_REVIEW);
        assertThat(source(bob, "上周GMV分布")).isEqualTo("rule");

        VerifiedTrial review = service.review(sam, id);
        assertThat(review.result().lineage().calibers()).containsExactly(draft.id());
        assertThat(review.wordings()).isEmpty();
        refused(ErrorCode.CONFLICT, () -> service.confirm(sam, id, review.modelVersion() - 1));
        assertThat(service.confirm(sam, id, review.modelVersion()).status())
                .isEqualTo(VerifiedQueryStatus.ACTIVE);
        refused(ErrorCode.CONFLICT, () -> service.confirm(sam, id, review.modelVersion() + 1));
        assertThat(source(bob, "上周GMV分布")).isEqualTo("verified:" + id);
    }

    @Test
    void aDisabledQuestionIsParsedAgainAndCanBeAddedAgain() {
        Complaint c = complaint("上周GMV分布");
        String id = publish(c, preview(c, "上周各省份的GMV"), "original").get(0).id();
        assertThat(service.disable(sam, id).status()).isEqualTo(VerifiedQueryStatus.DISABLED);
        assertThat(source(bob, "上周GMV分布")).isEqualTo("rule");
        assertThat(publish(c, preview(c, "上周各大区的GMV"), "original").get(0).id()).isEqualTo(id);
        assertThat(source(bob, "上周GMV分布")).isEqualTo("verified:" + id);
        service.disable(sam, id);
        long version = service.review(sam, id).modelVersion();
        assertThat(service.confirm(sam, id, version).status())
                .isEqualTo(VerifiedQueryStatus.ACTIVE);
    }

    @Test
    void whatTheConditionsLeaveOutIsPointedOut() {
        QuestionParser model =
                (question, semantics, scope) -> {
                    var q =
                            f.queries
                                    .parser()
                                    .parse(
                                            """
                                            {"version":"semq/v1","metrics":["成交额"],"dimensions":["大区"],
                                             "filters":{"field":"channel","op":"ne","value":"线下"},
                                             "having":{"field":"gmv","op":"between","value":[0,900000000]},
                                             "time":{"range":{"start":"2026-12-07","end":"2026-12-13"}},
                                             "options":{"rollup":"total","null_fill":0,"cache":"only"}}\
                                            """);
                    return new ParseOutcome.Understood(
                            q, QuestionFrame.fromQuery(q, List.of()), "model");
                };
        Complaint c = complaint("上周GMV分布");
        VerifiedQuestionService modeled = service(model);
        VerifiedTrial t = modeled.preview(sam, c.sessionId(), c.seq(), "上周线上各大区成交额");
        assertThat(t.conditions()).contains("渠道：不含线下", "2026年12月7日至2026年12月13日");
        assertThat(t.notes()).hasSize(2);
        assertThat(t.notes().get(0)).contains("2026-12-07", "不会随日期变化");
        assertThat(t.query()).contains("null_fill", "total").doesNotContain("cache");
        String id = publish(c, t, "corrected").get(0).id();
        // Names were resolved, so a caliber change finds the entry.
        var entry = f.semantics.current().verifiedQuery(id).orElseThrow();
        assertThat(entry.metrics()).containsExactly("gmv");
        assertThat(entry.dimensions()).containsExactly("area");
    }
}

package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.InMemoryQuestionMemory;
import io.staffos.agent.memory.SavedQuestion;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class QuestionServiceTest {
    private static final AgentFixture F = new AgentFixture();
    private final Scope sam = DemoModel.steward("sam");
    private final Scope bob = DemoModel.analyst("bob", "华南");
    private final InMemoryQuestionMemory memory = new InMemoryQuestionMemory();
    private final AtomicReference<Instant> now =
            new AtomicReference<>(Instant.parse("2026-12-15T02:00:00Z"));
    private final Clock clock =
            new Clock() {
                @Override
                public java.time.ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(java.time.ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return now.get();
                }
            };
    private final QuestionService service =
            new QuestionService(F.agent, F.events, memory, memory, clock);

    private long answerSeq(String sid, String message) {
        F.agent.ask(sid, message, sam);
        return F.events.after(sid, 0).stream()
                .filter(e -> e.type().equals(EventType.ANSWER))
                .reduce((a, b) -> b)
                .map(SessionEvent::seq)
                .orElseThrow();
    }

    @Test
    void answersAreSavedAsQuestionsThatStandOnTheirOwn() {
        String sid = F.agent.createSession(sam, "问数").id();
        answerSeq(sid, "上周各大区GMV");
        long south = answerSeq(sid, "那华南呢");
        SavedQuestion s = service.saveAnswer(sam, sid, south);
        assertThat(s.question()).isEqualTo("上周华南的GMV");
        assertThat(service.saveAnswer(sam, sid, south).id()).isEqualTo(s.id());
        now.set(now.get().plusSeconds(1));
        service.save(sam, "  本月订单数 ");
        assertThat(service.saved(sam))
                .extracting(SavedQuestion::question)
                .containsExactly("本月订单数", "上周华南的GMV");
        assertThat(service.saved(bob)).isEmpty();
        assertThatThrownBy(() -> service.delete(bob, s.id()))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
        service.delete(sam, s.id());
        assertThat(service.saved(sam)).hasSize(1);
        assertThatThrownBy(() -> service.save(sam, " ")).isInstanceOf(BiException.class);
        assertThatThrownBy(() -> service.save(sam, "问".repeat(201)))
                .isInstanceOf(BiException.class);
        // Only answers can be saved, and only from one's own conversations.
        assertThatThrownBy(() -> service.saveAnswer(sam, sid, 1))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
        assertThatThrownBy(() -> service.saveAnswer(bob, sid, south))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
    }

    @Test
    void savedQuestionsAreCapped() {
        for (int i = 0; i < QuestionService.MAX_SAVED; i++) {
            service.save(sam, "问题" + i);
        }
        assertThat(service.save(sam, "问题3").question()).isEqualTo("问题3");
        assertThatThrownBy(() -> service.save(sam, "再一个"))
                .hasMessageContaining("最多 " + QuestionService.MAX_SAVED);
    }

    @Test
    void feedbackIsOnePerAnswerAndChangeable() {
        String sid = F.agent.createSession(sam, "问数").id();
        long seq = answerSeq(sid, "上周各大区GMV");
        AnswerFeedback down = service.rate(sam, sid, seq, "down", "filter", "  应该只看华东 ");
        assertThat(down.question()).isEqualTo("上周各大区GMV");
        assertThat(down.standalone()).isEqualTo("上周按大区的GMV");
        assertThat(down.understood()).contains("指标：GMV");
        assertThat(down.comment()).isEqualTo("应该只看华东");
        now.set(now.get().plusSeconds(60));
        AnswerFeedback up = service.rate(sam, sid, seq, "up", null, "ignored");
        assertThat(up.reason()).isNull();
        assertThat(up.comment()).isNull();
        assertThat(up.createdAt()).isEqualTo(down.createdAt());
        assertThat(service.feedback(sam, "down", 30)).isEmpty();
        assertThat(service.feedback(sam, null, 30)).hasSize(1);
        assertThat(service.feedback(sam, "up", 0)).hasSize(1);

        assertThatThrownBy(() -> service.rate(sam, sid, seq, "meh", null, null))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> service.rate(sam, sid, seq, "down", "vibes", null))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> service.rate(sam, sid, seq, "up", "metric", null))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> service.rate(sam, sid, seq, "down", null, "长".repeat(501)))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> service.rate(bob, sid, seq, "up", null, null))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> service.rate(sam, sid, seq + 100, "up", null, null))
                .isInstanceOf(BiException.class);

        // Old feedback is dropped when new feedback comes in.
        now.set(now.get().plus(Duration.ofDays(181)));
        long other = answerSeq(sid, "本月订单数");
        service.rate(sam, sid, other, "down", null, " ");
        assertThat(service.feedback(sam, null, 365)).hasSize(1);
        assertThat(memory.find(sid, seq)).isEmpty();
    }
}

package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.NluPredictor;
import io.staffos.agent.nlq.NluPredictor.Language;
import io.staffos.agent.nlq.NluPredictor.Prediction;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentPilot;
import io.staffos.agent.route.IntentPilot.Mode;
import io.staffos.agent.route.IntentPilot.Status;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.time.HolidayCalendar;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class IntentPilotTest {
    private final AtomicInteger sql = new AtomicInteger();
    private final AtomicInteger deliveries = new AtomicInteger();
    private final AtomicInteger goals = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();
    private final LinkedBlockingQueue<IntentPilot.Observation> stats = new LinkedBlockingQueue<>();
    private final Scope user = DemoModel.steward("pilot");
    private final AgentFixture fixture =
            new AgentFixture(
                    null,
                    HolidayCalendar.NONE,
                    (who, targets, v) -> {
                        deliveries.incrementAndGet();
                        return null;
                    },
                    sql::incrementAndGet);

    private static Prediction predicted(Intent top) {
        var scores = new EnumMap<Intent, Double>(Intent.class);
        for (var label : Intent.values()) {
            scores.put(label, top == label ? 1.0 : 0.0);
        }
        return new Prediction("v1", scores, 0.7, 0.2);
    }

    private IntentPilot install(Mode mode, NluPredictor predictor, int timeout) {
        var pilot =
                new IntentPilot(
                        mode,
                        Set.of("t1"),
                        EnumSet.allOf(Language.class),
                        (text, language, deadline) -> {
                            calls.incrementAndGet();
                            return predictor.predict(text, language, deadline);
                        },
                        "v1",
                        timeout,
                        1,
                        stats::add);
        fixture.agent.useIntentPilot(pilot);
        fixture.agent.goals((sid, text, scope, datasets, events) -> {
            goals.incrementAndGet();
            return false;
        });
        return pilot;
    }

    private List<SessionEvent> ask(Scope scope, String q, String... datasets) {
        String id = fixture.agent.createSession(scope, "分流").id();
        fixture.agent.ask(id, q, scope, new AgentService.Ask(false, null, List.of(datasets)));
        return fixture.events.after(id, 0);
    }

    private static String onlyDialogue(List<SessionEvent> turn) {
        assertThat(turn)
                .extracting(SessionEvent::type)
                .containsExactly("user_message", "intent", "dialogue", "turn_done");
        return turn.get(2).payload().get("text").toString();
    }

    @Test
    void offAndTenantAllowlistNeverDispatch() {
        try (var pilot = install(Mode.OFF, (t, l, d) -> predicted(Intent.QUERY), 250)) {
            assertThat(pilot.enabled("t1")).isFalse();
            onlyDialogue(ask(user, "你好"));
        }
        try (var pilot = install(Mode.SHADOW, (t, l, d) -> predicted(Intent.QUERY), 250)) {
            assertThat(pilot.enabled("second")).isFalse();
            var other =
                    new Scope(
                            "second", "w", "a", user.roles(), user.attributes(), user.clearance());
            onlyDialogue(ask(other, "你好"));
        }
        assertThat(calls).hasValue(0);
        assertThat(stats).isEmpty();
    }

    @Test
    void shadowDoesNotWaitOrWriteAndDropsSaturatedWork() throws Exception {
        var running = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pilot =
                install(
                        Mode.SHADOW,
                        (t, l, d) -> {
                            running.countDown();
                            await(release);
                            return predicted(Intent.QUERY);
                        },
                        250)) {
            var first = ask(user, "你好");
            onlyDialogue(first);
            assertThat(running.await(2, TimeUnit.SECONDS)).isTrue();
            onlyDialogue(ask(user, "怎么使用"));
            release.countDown();
            var decisions =
                    List.of(stats.poll(2, TimeUnit.SECONDS), stats.poll(2, TimeUnit.SECONDS));
            assertThat(decisions).extracting(IntentPilot.Observation::status).contains(Status.BUSY);
            assertThat(calls).hasValue(1);
            assertThat(fixture.events.after(first.getFirst().sessionId(), 0)).isEqualTo(first);
            assertThat(sql).hasValue(0);
            assertThat(deliveries).hasValue(0);
        } finally {
            release.countDown();
        }
    }

    private static void await(CountDownLatch release) {
        try {
            release.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void shadowObservesRealRouteAndKeepsMixedQuery() throws Exception {
        try (var pilot = install(Mode.SHADOW, (t, l, d) -> predicted(Intent.HELP), 250)) {
            var turn = ask(user, "解释一下 GMV 的口径，再看看最近一个月的趋势");
            assertThat(turn)
                    .extracting(SessionEvent::type)
                    .containsExactly("user_message", "intent", "dialogue", "answer", "turn_done");
            var event = stats.poll(2, TimeUnit.SECONDS);
            assertThat(event.original()).isEqualTo(Intent.QUERY);
            assertThat(event.predicted()).isEqualTo(Intent.HELP);
            assertThat(event.language()).isEqualTo(Language.MIXED);
            assertThat(deliveries).hasValue(1);
            assertThat(calls).hasValue(1);
        }
    }

    @Test
    void stopBeforeGoalProjectionOrAnalysisEvenWhenModelWouldRun() {
        try (var pilot = install(Mode.SUGGEST, (t, l, d) -> predicted(Intent.ANALYSIS), 250)) {
            for (String text :
                    List.of(
                            "不要查询本月目标进度",
                            "Do not run a query for GMV",
                            "Show GMV 但不要执行查询",
                            "Don't generate a report",
                            "Explain GMV only, don't query",
                            "不要分析上周成交额下降原因",
                            "Only explain GMV without fetching data")) {
                onlyDialogue(ask(user, text));
            }
            assertThat(calls).hasValue(0);
            assertThat(goals).hasValue(0);
            assertThat(sql).hasValue(0);
            assertThat(deliveries).hasValue(0);
        }
    }

    @Test
    void definitionsUseOnlyCurrentScopeAndReplayHidesOldContent() {
        try (var pilot = install(Mode.SUGGEST, (t, l, d) -> predicted(Intent.METADATA), 250)) {
            var turn = ask(user, "Define GMV", "ds_trade");
            assertThat(onlyDialogue(turn))
                    .contains("Default definition", "Calculation", "Source", "Dimensions", "GMV");
            var event = turn.get(2);
            var guest = DemoModel.guest("visitor");
            assertThat(fixture.agent.visibleEvent(event, guest).payload())
                    .doesNotContainKey("metric");
            assertThat(onlyDialogue(ask(guest, "Define GMV")))
                    .doesNotContain("Default definition", "GMV");
            assertThat(onlyDialogue(ask(user, "Define GMV", "ds_inventory")))
                    .doesNotContain("Default definition", "GMV");
            assertThat(sql).hasValue(0);
            assertThat(deliveries).hasValue(0);
        }
    }

    @Test
    void acceptsOnlyConfidentNonQuerySuggestions() {
        for (Intent label : Intent.values()) {
            try (var pilot = install(Mode.SUGGEST, (t, l, d) -> predicted(label), 250)) {
                var turn = ask(user, "How do I explore metrics?");
                onlyDialogue(turn);
                var expected =
                        switch (label) {
                            case CHAT, HELP, DISCOVERY, METADATA -> label;
                            default -> Intent.UNKNOWN;
                        };
                assertThat(turn.get(1).payload()).containsEntry("intent", expected.name());
            }
        }
        assertThat(sql).hasValue(0);
        assertThat(deliveries).hasValue(0);
    }

    @Test
    void invalidLateOrLowConfidencePredictionCannotCauseQuery() {
        var scores = predicted(Intent.QUERY).scores();
        var release = new CountDownLatch(1);
        List<NluPredictor> variants =
                List.of(
                        (t, l, d) -> new Prediction("different", scores, 0, 0),
                        (t, l, d) -> new Prediction("v1", scores, 1, 1),
                        (t, l, d) -> {
                            throw new IllegalStateException();
                        },
                        (t, l, d) -> {
                            await(release);
                            return predicted(Intent.QUERY);
                        });
        for (var predictor : variants) {
            try (var pilot = install(Mode.SUGGEST, predictor, 100)) {
                assertThat(onlyDialogue(ask(user, "What does GMV mean?"))).contains("No query");
            }
        }
        release.countDown();
        assertThat(stats)
                .extracting(IntentPilot.Observation::status)
                .containsExactly(Status.INVALID, Status.ABSTAIN, Status.FAILED, Status.TIMEOUT);
        assertThat(sql).hasValue(0);
        assertThat(deliveries).hasValue(0);
    }

    @Test
    void nounSuffixIsNotAnExecutionVeto() {
        try (var pilot = install(Mode.SUGGEST, (t, l, d) -> predicted(Intent.CHAT), 250)) {
            var router = new io.staffos.agent.route.IntentRouter(fixture.skills);
            for (var noun : List.of("级别", "类别", "性别")) {
                // 此处核对分流边界。目录是否有该维度，仍由现有问数引擎判断。
                assertThat(pilot.suggest("上月按" + noun + "看订单数", router, () -> false, false))
                        .isNull();
            }
            assertThat(ask(user, "上月按性别看订单数"))
                    .extracting(SessionEvent::type)
                    .contains("clarification")
                    .doesNotContain("dialogue", "answer");
            onlyDialogue(ask(user, "请别执行上月订单查询"));
            onlyDialogue(ask(user, "讲一下变化率，先别更新工单"));
            onlyDialogue(ask(user, "如何使用报表？请勿分发给任何人"));
            assertThat(goals).hasValue(1);
            assertThat(deliveries).hasValue(0);
        }
    }

    @Test
    void existingClearQuestionAndChoiceDoNotReroute() {
        try (var pilot = install(Mode.SUGGEST, (t, l, d) -> predicted(Intent.CHAT), 250)) {
            assertThat(ask(user, "上周GMV")).extracting(SessionEvent::type).contains("answer");
            String id = fixture.agent.createSession(user, "点选").id();
            var fake = new io.staffos.agent.nlq.Turn.Choice("replace", "上周只看华东", "上周GMV", "上周GMV");
            fixture.agent.ask(id, "上周只看华东", user, new AgentService.Ask(false, fake));
            assertThat(fixture.events.after(id, 0))
                    .extracting(SessionEvent::type)
                    .contains("clarification")
                    .doesNotContain("answer");
            assertThat(calls).hasValue(0);
            assertThat(deliveries).hasValue(1);
        }
    }

    @Test
    void rejectsInvalidScoresAndThresholds() {
        var scores = new EnumMap<>(predicted(Intent.CHAT).scores());
        scores.remove(Intent.REPORT);
        assertThatThrownBy(() -> new Prediction("v1", scores, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        scores.put(Intent.REPORT, Double.NaN);
        assertThatThrownBy(() -> new Prediction("v1", scores, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Prediction("v1", predicted(Intent.HELP).scores(), 2, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

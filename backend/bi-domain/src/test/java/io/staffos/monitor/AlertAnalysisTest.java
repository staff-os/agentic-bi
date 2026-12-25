package io.staffos.monitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.monitor.AlertAnalyst.Request;
import io.staffos.monitor.AlertAnalyst.Result;
import io.staffos.monitor.AlertAnalyst.State;
import io.staffos.monitor.MonitorRun.Status;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 告警触发后的自动归因：以谁的权限、分析什么、限次、去重，以及分析失败时原告警照发。 */
class AlertAnalysisTest {
    private static final int PER_DAY = 2;

    private final MonitorFixture fx = new MonitorFixture();
    private final MemoryAnalysisLog log = new MemoryAnalysisLog();
    private final List<Request> asked = new ArrayList<>();
    private final List<String> people = new ArrayList<>();
    private Function<Request, Result> answer = r -> new Result(State.CONCLUDED, "变化集中在「直播」。");

    @BeforeEach
    void analyst() {
        fx.service.useAnalyst(
                (request, scope) -> {
                    asked.add(request);
                    people.add(scope.userId());
                    return answer.apply(request);
                },
                log,
                PER_DAY);
    }

    private static AlertSpec rule(
            Grain grain,
            @Nullable String split,
            Condition condition,
            boolean analyze,
            Scope... to) {
        return new AlertSpec(
                "gmv",
                grain,
                Map.of(),
                split,
                ConditionGroup.of(condition),
                LocalTime.of(9, 0),
                java.util.Arrays.stream(to).map(Scope::userId).toList(),
                Set.of(Channel.INBOX),
                Readiness.NONE,
                analyze);
    }

    private static AlertSpec drop(boolean analyze, Scope... to) {
        return rule(
                Grain.WEEK,
                "area",
                Condition.change("wow", Condition.Direction.DOWN, 5),
                analyze,
                to);
    }

    private String run(AlertSpec spec) {
        String id = fx.service.create(MonitorFixture.SAM, "规则", spec).item().id();
        fx.service.runNow(MonitorFixture.SAM, id);
        return id;
    }

    private String latest(Scope s) {
        return fx.inboxService.list(s, null).getFirst().body().plain();
    }

    @Test
    void aRuleThatDoesNotAskIsNotAnalyzed() {
        run(drop(false, MonitorFixture.ALICE));
        assertThat(asked).isEmpty();
        assertThat(latest(MonitorFixture.ALICE)).doesNotContain(AlertAnalyses.TITLE);
    }

    @Test
    void theAnalysisRunsAsTheRecipientOnTheFiredValue() {
        run(drop(true, MonitorFixture.ALICE, MonitorFixture.BOB));
        // bob 的华南没有触发，不分析。
        assertThat(people).containsExactly("alice");
        assertThat(asked)
                .containsExactly(
                        new Request("gmv", "last_week", "wow", Map.of("area", List.of("华东"))));
        assertThat(latest(MonitorFixture.ALICE)).contains("自动分析：变化集中在「直播」。");
    }

    @Test
    void theSameFindingIsAnalyzedOnceEvenByAnotherRule() {
        String id = run(drop(true, MonitorFixture.ALICE));
        fx.service.runNow(MonitorFixture.SAM, id);
        run(drop(true, MonitorFixture.ALICE));
        assertThat(asked).hasSize(1);
        assertThat(latest(MonitorFixture.ALICE)).contains("自动分析：变化集中在「直播」。");
    }

    @Test
    void eachPersonHasADailyLimitAndTheAlertStillArrives() {
        Condition any = Condition.threshold(">", 0);
        run(rule(Grain.WEEK, "area", any, true, MonitorFixture.SAM));
        assertThat(asked).hasSize(PER_DAY);
        List<InboxMessage> all = fx.inboxService.list(MonitorFixture.SAM, null);
        assertThat(all).hasSize(3);
        assertThat(all.stream().filter(m -> m.body().plain().contains("已达上限（每人每天 2 次）")))
                .hasSize(1);
        // 第二天重新计数，其他人不受影响。
        run(rule(Grain.WEEK, null, any, true, MonitorFixture.ALICE));
        assertThat(people).endsWith("alice");
        fx.clock.advance(Duration.ofDays(1));
        run(rule(Grain.WEEK, null, any, true, MonitorFixture.SAM));
        assertThat(people).endsWith("sam");
    }

    private List<String> rated(Scope s) {
        return fx.inboxService.list(s, null).getFirst().body().actions().stream()
                .filter(a -> a.kind().equals("rate_analysis"))
                .map(MessageBody.MessageAction::target)
                .toList();
    }

    @Test
    void onlyAConclusionCanBeRated() {
        run(drop(true, MonitorFixture.ALICE));
        var first = rated(MonitorFixture.ALICE);
        assertThat(first).hasSize(1);
        fx.clock.advance(Duration.ofSeconds(1));
        // 另一条规则沿用同一结论，评价也是同一份。
        run(drop(true, MonitorFixture.ALICE));
        assertThat(rated(MonitorFixture.ALICE)).isEqualTo(first);
        fx.clock.advance(Duration.ofSeconds(1));
        run(drop(false, MonitorFixture.ALICE));
        assertThat(rated(MonitorFixture.ALICE)).isEmpty();
        answer = r -> new Result(State.FLAT, "变化不显著");
        run(drop(true, MonitorFixture.SAM));
        assertThat(latest(MonitorFixture.SAM)).contains("没有得出原因");
        assertThat(rated(MonitorFixture.SAM)).isEmpty();
    }

    @Test
    void aConclusionThatFailedTheReviewIsNotSent() {
        answer = r -> new Result(State.REJECTED, "GMV 数字与证据不符");
        run(drop(true, MonitorFixture.ALICE));
        assertThat(rated(MonitorFixture.ALICE)).isEmpty();
        assertThat(latest(MonitorFixture.ALICE))
                .contains("GMV")
                .contains("自动分析：分析没有通过审查，未附结论。")
                .doesNotContain("与证据不符");
    }

    @Test
    void aFailureLeavesTheAlertAndCanBeTriedAgain() {
        answer =
                r -> {
                    throw new BiException(ErrorCode.INVALID_QUERY, "请选择当前有权查询且支持对比的指标");
                };
        String id = run(drop(true, MonitorFixture.ALICE));
        assertThat(latest(MonitorFixture.ALICE)).contains("自动分析没有完成：请选择当前有权查询且支持对比的指标。");
        answer =
                r -> {
                    throw new IllegalStateException("jdbc:secret");
                };
        MonitorRun again = fx.service.runNow(MonitorFixture.SAM, id);
        assertThat(again.status()).isEqualTo(Status.TRIGGERED);
        assertThat(asked).hasSize(2);
        assertThat(log.rows).isEmpty();
    }

    @Test
    void aThresholdIsMeasuredAgainstTheUsualPeriod() {
        Condition any = Condition.threshold(">", 0);
        run(rule(Grain.DAY, null, any, true, MonitorFixture.ALICE));
        run(rule(Grain.MONTH, null, any, true, MonitorFixture.ALICE));
        assertThat(asked)
                .extracting(Request::range, Request::compare)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("yesterday", "wow"),
                        org.assertj.core.groups.Tuple.tuple("last_month", "mom"));
    }

    @Test
    void theSwitchIsStoredOnlyWhenOnAndMustBeABoolean() {
        MonitorCodec codec = new MonitorCodec(fx.dashboardCodec);
        AlertSpec off = drop(false, MonitorFixture.ALICE);
        AlertSpec on = drop(true, MonitorFixture.ALICE);
        assertThat(codec.write(off)).doesNotContain("analyze");
        assertThat(codec.read(codec.write(off))).isEqualTo(off);
        assertThat(codec.read(codec.write(on))).isEqualTo(on);
        String bad = codec.write(on).replace("\"analyze\":true", "\"analyze\":\"yes\"");
        assertThatThrownBy(() -> codec.read(bad)).hasMessageContaining("只能是 true 或 false");
    }
}

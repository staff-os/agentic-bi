package io.staffos.monitor;

import static io.staffos.monitor.MonitorFixture.ALICE;
import static io.staffos.monitor.MonitorFixture.BOB;
import static io.staffos.monitor.MonitorFixture.SAM;
import static io.staffos.monitor.MonitorFixture.ZONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.monitor.AlertHistory.Judgement;
import io.staffos.monitor.Condition.Direction;
import io.staffos.monitor.ConditionGroup.Match;
import io.staffos.monitor.MonitorRun.RecipientResult;
import io.staffos.monitor.MonitorRun.Status;
import io.staffos.monitor.MonitorService.ItemView;
import io.staffos.monitor.MonitorService.TrialCondition;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.ColumnMask;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.DatasetPolicy.Unmatched;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Alerts with several conditions and anomaly conditions. */
class AlertConditionsTest {
    private static final Condition DROP = Condition.change("wow", Direction.DOWN, 5);
    private static final Condition HUGE = Condition.threshold(">", 1e15);
    private static final Condition ODD = Condition.anomaly(Direction.EITHER);

    private final MonitorFixture fx = new MonitorFixture();
    private final MonitorService service = fx.service;
    private final MonitorCodec codec = new MonitorCodec(fx.dashboardCodec);

    private static AlertSpec gmv(Grain grain, String split, Match match, Condition... conditions) {
        return new AlertSpec(
                "gmv",
                grain,
                Map.of(),
                split,
                new ConditionGroup(match, List.of(conditions)),
                LocalTime.of(9, 0),
                List.of("sam", "alice", "bob"),
                Set.of(Channel.INBOX),
                Readiness.NONE);
    }

    private MonitorRun run(AlertSpec a) {
        ItemView v = service.create(SAM, "组合告警", a);
        return service.runNow(SAM, v.item().id());
    }

    private String message(Scope s) {
        return fx.inboxService.list(s, null).get(0).body().plain();
    }

    private void today(LocalDate day) {
        fx.clock.set(day.atTime(10, 0).atZone(ZONE).toInstant());
    }

    // ------------------------------------------------------------------ combining

    @Test
    void allNeedsEveryConditionAndAnyNeedsOne() {
        MonitorRun all = run(gmv(Grain.WEEK, "area", Match.ALL, DROP, HUGE));
        assertThat(all.status()).isEqualTo(Status.QUIET);
        assertThat(all.summary()).isEqualTo("未触发");
        assertThat(all.recipients()).extracting(RecipientResult::note).containsOnlyNulls();

        MonitorRun any = run(gmv(Grain.WEEK, "area", Match.ANY, HUGE, DROP));
        assertThat(any.status()).isEqualTo(Status.TRIGGERED);
        assertThat(any.recipients())
                .extracting(RecipientResult::status)
                .containsExactly(Status.TRIGGERED, Status.TRIGGERED, Status.QUIET);
        // Only the condition that held is named in the record; the message says how each one did.
        String note = any.recipients().get(1).note();
        assertThat(note).startsWith("华东（¥").contains("；周环比下降超过 5%：-9.64%（对比期 ¥");
        assertThat(note).doesNotContain("高于");
        assertThat(message(ALICE))
                .contains("条件：任一满足")
                .contains("未满足 · 高于 ¥")
                .contains("已满足 · 周环比下降超过 5%：-9.64%（对比期 ¥");
        assertThat(fx.inboxService.list(ALICE, null).get(0).body().actions().get(0).target())
                .isEqualTo("为什么上周华东GMV下滑了");
    }

    @Test
    void severalComparisonsAreReadTogether() {
        // Wednesday of the outage: down on the day before and on the week before.
        today(LocalDate.of(2026, 12, 9));
        MonitorService.Trial t =
                service.tryAlert(
                        ALICE,
                        gmv(
                                Grain.DAY,
                                null,
                                Match.ALL,
                                Condition.change("dod", Direction.DOWN, 5),
                                Condition.change("wow", Direction.DOWN, 5)));
        assertThat(t.checks())
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.fired()).isTrue();
                    assertThat(r.conditions())
                            .extracting(TrialCondition::label)
                            .containsExactly("日环比下降超过 5%", "周环比下降超过 5%");
                    assertThat(r.conditions().get(0).detail())
                            .isNotEqualTo(r.conditions().get(1).detail())
                            .startsWith("-");
                    assertThat(r.rate()).isEqualTo(r.conditions().get(0).detail().split("（")[0]);
                });
    }

    @Test
    void repeatedRunsStillRemindOnce() {
        ItemView v = service.create(SAM, "一次", gmv(Grain.WEEK, "area", Match.ANY, DROP, ODD));
        assertThat(v.condition()).isEqualTo("任一满足：周环比下降超过 5%；异常波动");
        service.runNow(SAM, v.item().id());
        service.runNow(SAM, v.item().id());
        assertThat(fx.inboxService.list(ALICE, null)).hasSize(1);
    }

    // ------------------------------------------------------------------ anomalies

    @Test
    void anAnomalyFiresWithItsNormalRangeForEachRecipientsOwnRows() {
        MonitorRun run = run(gmv(Grain.WEEK, "area", Match.ALL, ODD));
        assertThat(run.recipients())
                .extracting(RecipientResult::user, RecipientResult::status)
                .contains(
                        org.assertj.core.groups.Tuple.tuple("alice", Status.TRIGGERED),
                        org.assertj.core.groups.Tuple.tuple("bob", Status.QUIET));
        assertThat(run.recipients().get(1).note())
                .matches("华东（¥[\\d.]+万，正常区间 ¥[\\d.]+万 ~ ¥[\\d.]+万）");
        assertThat(message(ALICE)).contains(" · 正常区间 ¥").contains("条件：异常波动");
        assertThat(fx.inboxService.list(ALICE, null).get(0).body().actions().get(0).target())
                .isEqualTo("为什么上周华东GMV下滑了");
        assertThat(fx.inboxService.list(BOB, null)).isEmpty();
    }

    @Test
    void theDirectionOfAnAnomalyMatters() {
        today(LocalDate.of(2026, 12, 9));
        Condition down = Condition.anomaly(Direction.DOWN);
        Condition up = Condition.anomaly(Direction.UP);
        MonitorService.Trial t =
                service.tryAlert(ALICE, gmv(Grain.DAY, null, Match.ANY, down, up, ODD));
        List<TrialCondition> found = t.checks().get(0).conditions();
        assertThat(found).extracting(TrialCondition::label).containsExactly("异常下降", "异常上涨", "异常波动");
        assertThat(found).extracting(TrialCondition::met).containsExactly(true, false, true);
        // The range is shown whether or not the condition holds.
        assertThat(found.get(1).detail()).startsWith("正常区间 ¥").isEqualTo(found.get(0).detail());

        // An ordinary weekend is not an anomaly: it is compared with earlier weekends.
        today(LocalDate.of(2026, 12, 6));
        assertThat(
                        service.tryAlert(ALICE, gmv(Grain.DAY, null, Match.ALL, ODD))
                                .checks()
                                .get(0)
                                .fired())
                .isFalse();
    }

    @Test
    void tooLittleHistoryNeverFiresAndSaysWhy() {
        // The demo data starts on 2026-08-17: three complete weeks.
        today(LocalDate.of(2026, 9, 8));
        MonitorRun run = run(gmv(Grain.WEEK, "area", Match.ALL, ODD));
        assertThat(run.status()).isEqualTo(Status.QUIET);
        assertThat(run.summary()).isEqualTo("未触发，异常波动未判断");
        assertThat(run.recipients().get(1).note())
                .isEqualTo("异常波动未判断：华东（历史数据不足，需要连续 8 周的数据，当前 3 周）");
        assertThat(run.recipients().get(0).note()).contains("华东、").contains("华南").contains("华北");

        TrialCondition odd =
                service.tryAlert(ALICE, gmv(Grain.WEEK, null, Match.ALL, ODD))
                        .checks()
                        .get(0)
                        .conditions()
                        .get(0);
        assertThat(odd.judged()).isFalse();
        assertThat(odd.met()).isFalse();

        // Another condition can still fire; the record keeps the reason.
        MonitorRun any = run(gmv(Grain.WEEK, null, Match.ANY, Condition.threshold(">", 0), ODD));
        assertThat(any.status()).isEqualTo(Status.TRIGGERED);
        assertThat(any.recipients().get(1).note())
                .startsWith("GMV（¥")
                .contains("；高于 ¥0.00）")
                .endsWith("；异常波动未判断：历史数据不足，需要连续 8 周的数据，当前 3 周");
        assertThat(message(ALICE)).contains("无法判断 · 异常波动：历史数据不足");
    }

    @Test
    void aPeriodWithoutDataIsNotJudged() {
        // The demo data ends on 2026-12-14.
        today(LocalDate.of(2026, 12, 17));
        MonitorRun run = run(gmv(Grain.DAY, null, Match.ANY, HUGE, DROP, ODD));
        assertThat(run.status()).isEqualTo(Status.QUIET);
        assertThat(run.recipients()).extracting(RecipientResult::note).contains("异常波动未判断：本期没有数据");
    }

    /** The demo model with the trade dataset's channel field raised to sensitivity 2. */
    private static SemanticModel sensitiveChannel(SemanticModel m) {
        Dataset ds = m.dataset("ds_trade").orElseThrow();
        List<DatasetField> fields =
                ds.fields().stream()
                        .map(f ->
                                f.key().equals("channel")
                                        ? new DatasetField(
                                                f.key(),
                                                f.expr(),
                                                f.dataType(),
                                                f.semanticType(),
                                                2,
                                                f.dimension(),
                                                f.description())
                                        : f)
                        .toList();
        Dataset changed =
                new Dataset(
                        ds.key(),
                        ds.name(),
                        ds.domain(),
                        ds.type(),
                        ds.grain(),
                        ds.dataSource(),
                        ds.baseTable(),
                        ds.baseAlias(),
                        ds.joins(),
                        ds.timeField(),
                        ds.freshnessSla(),
                        fields,
                        ds.baseSql(),
                        null,
                        List.of());
        return m.toBuilder()
                .datasets(m.datasets().stream().map(d -> d == ds ? changed : d).toList())
                .build();
    }

    @Test
    void maskedMembersAreNotJudged() {
        DatasetPolicy masked =
                new DatasetPolicy(
                        false,
                        Unmatched.NONE,
                        Targets.NOBODY,
                        List.of(),
                        List.of(new ColumnMask("channel", MaskPattern.FIRST_CHAR)));
        DatasetPolicies policies =
                new DatasetPolicies() {
                    @Override
                    public Optional<DatasetPolicy> find(String tenant, String dataset) {
                        return dataset.equals("ds_trade") ? Optional.of(masked) : Optional.empty();
                    }

                    @Override
                    public long revision(String tenant) {
                        return 1;
                    }
                };
        MonitorService restricted =
                new MonitorFixture(policies, AlertConditionsTest::sensitiveChannel).service;
        AlertSpec a = gmv(Grain.WEEK, "channel", Match.ANY, HUGE, ODD);
        // Alice sees the channels masked, sam in full.
        assertThat(restricted.tryAlert(ALICE, a).checks())
                .isNotEmpty()
                .allSatisfy(r -> {
                    assertThat(r.fired()).isFalse();
                    assertThat(r.conditions().get(1).judged()).isFalse();
                    assertThat(r.conditions().get(1).detail()).isEqualTo("拆分维度已脱敏，无法读取历史数据");
                });
        assertThat(restricted.tryAlert(SAM, a).checks())
                .isNotEmpty()
                .allSatisfy(r -> assertThat(r.conditions().get(1).judged()).isTrue());
    }

    @Test
    void historyStopsAtTheFirstGap() {
        LocalDate start = LocalDate.of(2026, 12, 14);
        Map<LocalDate, Double> days = new HashMap<>();
        for (int i = 0; i < 30; i++) {
            days.put(start.minusDays(i), 100.0 + i % 3);
        }
        Judgement whole = AlertHistory.judge(Grain.DAY, start, days);
        assertThat(whole.reason()).isNull();
        assertThat(whole.latest()).isNotNull();
        days.remove(start.minusDays(14));
        assertThat(AlertHistory.judge(Grain.DAY, start, days).reason())
                .isEqualTo("历史数据不足，需要连续 15 天的数据，当前 14 天");
        days.remove(start);
        assertThat(AlertHistory.judge(Grain.DAY, start, days))
                .isEqualTo(new Judgement(null, AlertHistory.NO_VALUE));
        LocalDate month = LocalDate.of(2026, 11, 1);
        assertThat(AlertHistory.judge(Grain.MONTH, month, Map.of(month, 1.0)).reason())
                .isEqualTo("历史数据不足，需要连续 8 个月的数据，当前 1 个月");
    }

    // ------------------------------------------------------------------ format and rules

    @Test
    void groupsRoundTripAndSingleConditionsKeepTheirFormat() {
        AlertSpec many = gmv(Grain.WEEK, "area", Match.ANY, DROP, HUGE, ODD);
        String json = codec.write(many);
        assertThat(codec.read(json)).isEqualTo(many);
        assertThat(json).contains("\"match\":\"any\"").doesNotContain("\"condition\":");

        String one = codec.write(gmv(Grain.WEEK, null, Match.ANY, DROP));
        assertThat(one)
                .contains(
                        "\"condition\":{\"kind\":\"change\",\"compare\":\"wow\",\"direction\":\"down\",\"percent\":5.0}")
                .doesNotContain("match")
                .doesNotContain("conditions");
        String odd = codec.write(gmv(Grain.WEEK, null, Match.ALL, ODD));
        assertThat(odd).contains("\"condition\":{\"kind\":\"anomaly\",\"direction\":\"either\"}");
        assertThat(codec.read(odd)).isEqualTo(gmv(Grain.WEEK, null, Match.ALL, ODD));
    }

    private void refused(String conditions, String message, String field) {
        String json =
                ("{'type':'alert','metric':'gmv','grain':'week','time':'09:00','recipients':['sam'],"
                     + "'channels':['inbox'],"
                                + conditions
                                + "}")
                        .replace('\'', '"');
        assertThatThrownBy(() -> service.create(SAM, "x", codec.read(json)))
                .hasMessage(message)
                .satisfies(
                        e -> assertThat(((BiException) e).details()).containsEntry("field", field));
    }

    @Test
    void badGroupsSayWhichConditionIsWrong() {
        String odd = "{'kind':'anomaly'}";
        String above = "{'kind':'threshold','op':'>','value':%d}";
        refused("'conditions':[" + odd + "]", "缺少「match」", "match");
        refused("'match':'none','conditions':[" + odd + "]", "条件关系只能是 all 或 any", "match");
        refused("'match':'all','condition':" + odd, "match 只能和 conditions 一起使用", "match");
        refused(
                "'match':'all','condition':" + odd + ",'conditions':[" + odd + "]",
                "condition 和 conditions 只能填写一个",
                "condition");
        refused("'match':'all','conditions':{}", "需要一个数组", "conditions");
        refused("'match':'all','conditions':[]", "至少需要一个告警条件", "conditions");
        refused("'match':'all','conditions':[" + odd + "," + odd + "]", "告警条件不能重复", "conditions");
        // One level only.
        refused(
                "'match':'all','conditions':[" + odd + ",{'match':'any','conditions':[]}]",
                "不认识的字段：match",
                "conditions[1].match");
        refused(
                "'match':'all','conditions':["
                        + String.join(
                                ",",
                                List.of(1, 2, 3, 4, 5, 6).stream()
                                        .map(i -> above.formatted(i))
                                        .toList())
                        + "]",
                "告警条件不能超过 5 个",
                "conditions");
        refused(
                "'match':'any','conditions':["
                        + odd
                        + ",{'kind':'change','compare':'mom','direction':'up','percent':5}]",
                "上周只能用 周环比、同比 对比",
                "conditions[1].compare");
        refused(
                "'condition':{'kind':'anomaly','direction':'sideways'}",
                "方向只能是 down、up 或 either",
                "condition.direction");
    }
}

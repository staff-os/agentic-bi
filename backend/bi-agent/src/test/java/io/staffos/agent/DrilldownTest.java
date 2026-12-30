package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Claim;
import io.staffos.review.Evidence;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.MetricCaliber;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.jdbc.core.JdbcTemplate;

/** 维度取值多于预览行数时，归因和周报仍须按全部取值判断。 */
@Execution(ExecutionMode.SAME_THREAD)
class DrilldownTest {
    private static final Scope STEWARD = DemoModel.steward("alice");

    /** 增加若干与直播相同的渠道，只让排在最后的渠道在华东大跌，另一个渠道小跌。 */
    private static AgentFixture channels(int extra) {
        AgentFixture f = AttributionGraphTest.fixture(List.of(), List.of());
        var jdbc = new JdbcTemplate(f.warehouse);
        var from = AttributionCases.MONDAY;
        jdbc.update(
                "INSERT INTO fct_trade_di SELECT t.dt, t.region_code, 'z' || LPAD(n.x, 3, '0'),"
                    + " t.pay_amount, t.refund_amount, t.order_cnt, t.pay_user_cnt,"
                    + " t.visit_user_cnt, t.is_test_account, t.top_buyer_phone FROM fct_trade_di t"
                    + " CROSS JOIN SYSTEM_RANGE(1, ?) n(x) WHERE t.channel = '直播' AND t.dt BETWEEN"
                    + " ? AND ?",
                extra,
                from.minusDays(7),
                from.plusDays(6));
        String change =
                "UPDATE fct_trade_di SET pay_amount = pay_amount * ? WHERE channel = ? AND dt >= ?";
        String east = " AND region_code IN (SELECT region_code FROM dim_region WHERE area = '华东')";
        // 两周同时放大，总变化不会因为渠道多而变得不显著。
        jdbc.update(change + east, extra, name(extra), from.minusDays(7));
        jdbc.update(change + east, 0.01, name(extra), from);
        jdbc.update(change, 0.97, "z002", from);
        return f;
    }

    private static String name(int n) {
        return String.format("z%03d", n);
    }

    private static AnalysisReport explain(AgentFixture f, Map<String, List<String>> where) {
        SkillRun run = f.agent.attribute("gmv", "last_week", "wow", where, STEWARD);
        assertThat(Objects.requireNonNull(run.review()).passed()).isTrue();
        return Objects.requireNonNull(run.report());
    }

    private static Evidence evidence(AnalysisReport report, String id) {
        return report.evidence().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow();
    }

    private static double sum(Evidence e, String column) {
        return e.rows().stream().mapToDouble(r -> ((Number) r.get(column)).doubleValue()).sum();
    }

    /** 各取值的变化合计必须等于第一步得到的总变化，不能只和自己的合计比较。 */
    private static void covers(AnalysisReport report, String total) {
        var head = evidence(report, total).rows().getFirst();
        double current = (double) head.get("current");
        double previous = (double) head.get("previous");
        Evidence drill = evidence(report, "drill:channel");
        assertThat(sum(drill, "current")).isCloseTo(current, within(1.0));
        assertThat(sum(drill, "delta")).isCloseTo(current - previous, within(1.0));
    }

    @Test
    void everyValueIsReadWhenThereAreMoreThanThePreviewShows() {
        AnalysisReport report = explain(channels(30), Map.of());
        Evidence drill = evidence(report, "drill:channel");
        assertThat(drill.rows()).hasSize(34);
        assertThat(drill.rows().getFirst()).containsEntry("channel", name(30));
        covers(report, "confirm");
        assertThat(report.claims())
                .extracting(Claim::text)
                .anyMatch(t -> t.startsWith("按渠道看，「" + name(30) + "」贡献了"));
    }

    @Test
    void deeperLayersReadEveryValueToo() {
        // 华东的贡献略高于末位渠道，先定位到华东，第二层再在 34 个渠道里找。
        AgentFixture f = channels(30);
        String sid = f.agent.createSession(STEWARD, "归因").id();
        f.agent.ask(sid, "为什么上周GMV下滑了", STEWARD);
        AnalysisReport report =
                f.events.after(sid, 0).stream()
                        .map(e -> e.payload().get("report"))
                        .filter(AnalysisReport.class::isInstance)
                        .map(AnalysisReport.class::cast)
                        .findFirst()
                        .orElseThrow();
        assertThat(evidence(report, "path:gmv").rows())
                .extracting(r -> r.get("value"))
                .containsExactly("华东", name(30));
    }

    @Test
    void weeklyReportsReadEveryValue() {
        SkillRun run =
                channels(30)
                        .agent
                        .runSkill(
                                "weekly-business-report",
                                Map.of("metrics", List.of("gmv"), "dimensions", List.of("channel")),
                                STEWARD);
        AnalysisReport report = Objects.requireNonNull(run.report());
        assertThat(evidence(report, "drill:channel").rows().getFirst())
                .containsEntry("channel", name(30));
        covers(report, "kpi:gmv");
    }

    /** 正好 200 个仍能读全，多一个就不能判断谁变化最大。 */
    @Test
    void tooManyValuesAreNotJudged() {
        AnalysisReport full = explain(channels(196), Map.of());
        assertThat(evidence(full, "drill:channel").rows()).hasSize(200);
        covers(full, "confirm");

        AgentFixture f = channels(197);
        SkillRun run = f.agent.attribute("gmv", "last_week", "wow", Map.of(), STEWARD);
        AnalysisReport report = Objects.requireNonNull(run.report());
        assertThat(report.evidence()).extracting(Evidence::id).doesNotContain("drill:channel");
        assertThat(report.conclusion()).doesNotContain("「z");
        assertThat(run.nodes().stream().filter(n -> n.id().equals("drill:channel")).findFirst())
                .get()
                .satisfies(n -> assertThat(n.summary()).contains("渠道", "超过 200 个", "没有判断"));
        assertThat(run.nodes().stream().filter(n -> n.step().equals("path")).findFirst())
                .get()
                .satisfies(n -> assertThat(n.summary()).contains("渠道取值过多，没有判断"));
        assertThat(Objects.requireNonNull(run.review()).passed()).isTrue();
    }

    /** 对比期为负数时，减少亏损是上涨，不能写成下降。 */
    @Test
    void aSmallerLossIsARise() {
        AgentFixture f = AttributionGraphTest.fixture(List.of(), List.of());
        var jdbc = new JdbcTemplate(f.warehouse);
        jdbc.update("UPDATE fct_trade_di SET pay_amount = -pay_amount");
        jdbc.update(
                "UPDATE fct_trade_di SET pay_amount = pay_amount * 0.5 WHERE channel = '直播' AND dt"
                        + " >= ?",
                AttributionCases.MONDAY);
        AnalysisReport report = explain(f, Map.of());
        assertThat((double) evidence(report, "confirm").rows().getFirst().get("change"))
                .isPositive();
        assertThat(evidence(report, "drill:channel").rows().getFirst())
                .containsEntry("channel", "直播");
        assertThat(report.conclusion()).contains("周环比 +");
    }

    /** 各渠道的最大值相加不是总体的最大值，只列变化，不写贡献度。 */
    @Test
    void theLargestValueHasNoShares() {
        AgentFixture f =
                AttributionGraphTest.fixture(
                        List.of(new AttributionCases.Effect("1 = 1", 0.5, 0.5)), List.of());
        f.semantics.update(b -> {
            var model = f.semantics.current();
            var gmv = model.metric("gmv").orElseThrow();
            var c = model.caliber(gmv.defaultCaliber()).orElseThrow();
            var field = Objects.requireNonNull(c.aggregation()).field();
            return b.putCaliber(
                    new MetricCaliber(
                            c.id(),
                            c.metric(),
                            c.version(),
                            c.dataset(),
                            new Aggregation(AggFunction.MAX, field),
                            null,
                            null,
                            c.filters(),
                            c.timeField(),
                            Additivity.SEMI_ADDITIVE,
                            c.scenario(),
                            c.effectiveFrom(),
                            c.effectiveTo(),
                            c.status(),
                            c.approver(),
                            null,
                            c.replaces(),
                            null,
                            null));
        });
        AnalysisReport report = explain(f, Map.of());
        assertThat(evidence(report, "drill:channel").columns()).doesNotContain("contribution");
        assertThat(report.claims()).extracting(Claim::text).noneMatch(t -> t.contains("贡献了"));
        assertThat(report.evidence()).extracting(Evidence::id).doesNotContain("path:gmv");
    }
}

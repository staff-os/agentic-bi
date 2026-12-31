package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.AttributionCases.Case;
import io.staffos.agent.AttributionCases.Effect;
import io.staffos.agent.AttributionGraph.Mode;
import io.staffos.agent.AttributionGraph.Outcome;
import io.staffos.agent.plan.TaskNode;
import io.staffos.agent.tool.EventMatcher;
import io.staffos.agent.tool.MetricParts;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Claim;
import io.staffos.review.ReviewResult;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.BusinessEvent;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.NonAdditiveSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.jdbc.core.JdbcTemplate;

/** 图谱辅助归因：按已知原因的样例对比改动前后，并核对开关、权限和构成拆解。 */
@Execution(ExecutionMode.SAME_THREAD)
class AttributionGraphTest {
    private final Scope steward = DemoModel.steward("alice");

    private record Run(
            List<TaskNode> nodes, @Nullable AnalysisReport report, @Nullable ReviewResult review) {
        String conclusion() {
            return report == null ? "" : report.conclusion();
        }

        List<String> ids() {
            return nodes.stream().map(TaskNode::id).toList();
        }
    }

    private static Run run(AgentFixture f, String question, Scope scope) {
        String sid = f.agent.createSession(scope, "归因").id();
        f.agent.ask(sid, question, scope);
        List<TaskNode> nodes = new ArrayList<>();
        AnalysisReport report = null;
        ReviewResult review = null;
        for (var e : f.events.after(sid, 0)) {
            if (e.payload().get("nodes") instanceof List<?> l && l.getFirst() instanceof TaskNode) {
                l.forEach(n -> nodes.add((TaskNode) n));
            }
            if (e.payload().get("report") instanceof AnalysisReport r) {
                report = r;
            }
            if (e.payload().get("review") instanceof ReviewResult r) {
                review = r;
            }
        }
        return new Run(nodes, report, review);
    }

    /** 上周复制前一周的数据，再按样例制造变化。 */
    static AgentFixture fixture(List<Effect> effects, List<BusinessEvent> events) {
        AgentFixture f = new AgentFixture();
        var jdbc = new JdbcTemplate(f.warehouse);
        var from = AttributionCases.MONDAY;
        var to = from.plusDays(6);
        jdbc.update("DELETE FROM fct_trade_di WHERE dt BETWEEN ? AND ?", from, to);
        jdbc.update(
                "INSERT INTO fct_trade_di SELECT DATEADD('DAY', 7, dt), region_code, channel,"
                    + " pay_amount, refund_amount, order_cnt, pay_user_cnt, visit_user_cnt,"
                    + " is_test_account, top_buyer_phone FROM fct_trade_di WHERE dt BETWEEN ? AND"
                    + " ?",
                from.minusDays(7),
                to.minusDays(7));
        for (Effect e : effects) {
            jdbc.update(
                    "UPDATE fct_trade_di SET pay_amount = pay_amount * ?, order_cnt ="
                        + " ROUND(order_cnt * ?), pay_user_cnt = ROUND(pay_user_cnt * ?),"
                        + " visit_user_cnt = ROUND(visit_user_cnt * ?) WHERE dt BETWEEN ? AND ? AND"
                        + " "
                            + e.where()
                                    .replaceAll(
                                            "(province|area)( =| IN)",
                                            "(SELECT r.$1 FROM dim_region r WHERE r.region_code ="
                                                    + " fct_trade_di.region_code)$2"),
                    e.trade(),
                    e.trade(),
                    e.trade(),
                    e.visits(),
                    from,
                    to);
        }
        var old = f.semantics.current().events().stream().map(BusinessEvent::id).toList();
        f.semantics.update(b -> {
            // 演示事件改到很早以前，只保留样例事件的影响。
            b.events(
                    f.semantics.current().events().stream()
                            .filter(e -> old.contains(e.id()))
                            .map(e ->
                                    new BusinessEvent(
                                            e.id(),
                                            e.type(),
                                            e.name(),
                                            from.minusYears(3),
                                            from.minusYears(3),
                                            e.metrics(),
                                            e.scope(),
                                            e.source(),
                                            e.confidence()))
                            .toList());
            b.events(events);
            return b;
        });
        return f;
    }

    private static @Nullable String cause(Run r, Case c) {
        return c.events().stream()
                .map(BusinessEvent::name)
                .filter(n -> r.conclusion().contains("主要原因：" + n))
                .findFirst()
                .orElse(null);
    }

    /** 归因结果与标注一致才算对。错误归因指写出了不该写的主要原因。 */
    @Test
    void knownCausesAreFoundWithoutBlamingOtherEvents() throws Exception {
        Map<String, int[]> totals = new java.util.TreeMap<>();
        List<String> table = new ArrayList<>();
        for (Case c : AttributionCases.ALL) {
            AgentFixture f = fixture(c.effects(), c.events());
            List<String> cells = new ArrayList<>();
            for (Mode mode : List.of(Mode.OFF, Mode.SHADOW, Mode.ACTIVE)) {
                f.attribution(mode);
                Run r = run(f, c.question(), steward);
                assertThat(r.report()).as(c.id() + " " + mode).isNotNull();
                assertThat(java.util.Objects.requireNonNull(r.review()).passed())
                        .as(c.id())
                        .isTrue();
                String found = cause(r, c);
                boolean right = java.util.Objects.equals(found, c.cause());
                int[] t = totals.computeIfAbsent(mode.name(), k -> new int[2]);
                t[0] += right ? 1 : 0;
                t[1] += !right && found != null ? 1 : 0;
                cells.add((right ? "对" : found == null ? "漏" : "错") + " " + r.ids());
            }
            assertThat(cells.get(1)).as("影子模式不改变计划和结论").isEqualTo(cells.get(0));
            table.add("| " + c.id() + " | " + cells.get(0) + " | " + cells.get(2) + " |");
        }
        int[] off = java.util.Objects.requireNonNull(totals.get("OFF"));
        int[] active = java.util.Objects.requireNonNull(totals.get("ACTIVE"));
        List<String> lines = new ArrayList<>();
        lines.add("# 图谱辅助归因对照");
        lines.add("");
        lines.add("样例 " + AttributionCases.ALL.size() + " 道。");
        lines.add("- 原版：判断正确 " + off[0] + "，错误归因 " + off[1]);
        lines.add("- 启用：判断正确 " + active[0] + "，错误归因 " + active[1]);
        lines.add("");
        lines.add("| 样例 | 原版 | 启用 |");
        lines.add("| --- | --- | --- |");
        lines.addAll(table);
        Path out = Path.of("target", "attribution-eval.md");
        Files.write(out, lines);
        assertThat(off[1]).as(String.join("\n", lines)).isZero();
        assertThat(active[1]).as(String.join("\n", lines)).isZero();
        assertThat(active[0]).as(String.join("\n", lines)).isEqualTo(AttributionCases.ALL.size());
        assertThat(active[0]).isGreaterThan(off[0]);
    }

    private static Case sample(String id) {
        return AttributionCases.ALL.stream()
                .filter(c -> c.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void eventDimensionsAreAppendedWithAReasonAndOnlyWhenVisible() {
        Case c = sample("province");
        AgentFixture f = fixture(c.effects(), c.events());
        var outcomes = f.attribution(Mode.ACTIVE);
        Run r = run(f, c.question(), steward);
        assertThat(r.ids())
                .containsExactly(
                        "confirm",
                        "drill:area",
                        "drill:channel",
                        "drill:province",
                        "path:gmv",
                        "events",
                        "report");
        assertThat(r.nodes().get(3).title()).contains("省份").contains("同期事件涉及");
        assertThat(r.nodes().get(1).title()).doesNotContain("同期事件");
        assertThat(outcomes).containsExactly(Outcome.DIMENSIONS);
        // 只能看华南的用户看不到这条事件，计划里也不能出现线索。
        Run south = run(f, c.question(), DemoModel.analyst("bob", "华南"));
        assertThat(south.ids()).doesNotContain("drill:province");
        assertThat(south.nodes().toString()).doesNotContain("同期事件涉及", "上海");
    }

    /** 管理员不受行权限约束，能看到只写了省份的事件。原计划没有按省份拆解，靠逐层定位确认；事件范围与定位不符时不能写成主要原因。 */
    @Test
    void anEventOutsideTheOriginalDimensionsCanNowBeConfirmed() {
        Case c = sample("hidden-scope");
        AgentFixture f = fixture(c.effects(), c.events());
        Scope admin = DemoModel.admin("ada");
        f.attribution(Mode.OFF);
        assertThat(run(f, c.question(), admin).conclusion()).contains("主要原因：未标大区的事件", "上海");
        f.attribution(Mode.ACTIVE);
        assertThat(run(f, c.question(), admin).conclusion()).contains("主要原因：未标大区的事件", "上海");
    }

    @Test
    void dimensionsTheUserChoseAreKept() {
        Case c = sample("province");
        AgentFixture f = fixture(c.effects(), c.events());
        f.attribution(Mode.ACTIVE);
        String sid = f.agent.createSession(steward, "归因").id();
        f.agent.ask(sid, c.question(), steward);
        String plan =
                f.events.after(sid, 0).stream()
                        .map(e -> e.payload().get("planId"))
                        .filter(String.class::isInstance)
                        .map(String.class::cast)
                        .findFirst()
                        .orElseThrow();
        String again = f.agent.reanalyze(plan, List.of("channel"), steward, Runnable::run);
        var nodes =
                f.events.after(sid, 0).stream()
                        .filter(e ->
                                again.equals(e.payload().get("planId"))
                                        && e.payload().containsKey("nodes"))
                        .findFirst()
                        .orElseThrow()
                        .payload()
                        .get("nodes");
        assertThat(String.valueOf(nodes))
                .contains("drill:channel")
                .doesNotContain("drill:province");
    }

    private static Claim parts(Run r) {
        return java.util.Objects.requireNonNull(r.report()).claims().stream()
                .filter(c -> c.text().contains("的构成："))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void ratiosAreSplitIntoNumeratorAndDenominator() {
        AgentFixture f = fixture(List.of(new Effect("channel = '搜索'", 1, 2)), List.of());
        var outcomes = f.attribution(Mode.ACTIVE);
        Run r = run(f, "为什么上周支付转化率下降了", steward);
        assertThat(outcomes).containsExactly(Outcome.PARTS);
        assertThat(r.ids()).startsWith("confirm", "parts:pay_cvr", "drill:area").endsWith("report");
        Claim claim = parts(r);
        assertThat(claim.kind()).isEqualTo(Claim.Kind.FACT);
        assertThat(claim.text()).contains("支付用户数", "访问用户数", "+0.00%");
        // 本期、对比期和变化都要能在证据表里核对到。
        assertThat(claim.figures()).hasSize(6);
        assertThat(r.conclusion()).contains("变化主要来自「访问用户数」").doesNotContain("主要原因");
        assertThat(java.util.Objects.requireNonNull(r.review()).passed()).isTrue();
    }

    private static void addAov(AgentFixture f) {
        f.semantics.update(b ->
                b.putMetric(
                                new Metric(
                                        "aov",
                                        "客单价",
                                        List.of(),
                                        "GMV 除以订单数",
                                        "trade",
                                        MetricType.COMPOSITE,
                                        "CNY",
                                        "currency",
                                        Polarity.HIGHER_BETTER,
                                        "aov@v1",
                                        "trade-data-team",
                                        List.of("gmv", "order_cnt"),
                                        null))
                        .putCaliber(
                                new MetricCaliber(
                                        "aov@v1",
                                        "aov",
                                        1,
                                        "",
                                        null,
                                        null,
                                        null,
                                        List.of(),
                                        "",
                                        Additivity.NON_ADDITIVE,
                                        "测试",
                                        null,
                                        null,
                                        CaliberStatus.ACTIVE,
                                        "bob",
                                        "gmv / order_cnt",
                                        null,
                                        null,
                                        null)));
    }

    @Test
    void eventsOfAnInputMetricStayUnverifiedClues() {
        var clue =
                new BusinessEvent(
                        "ev_orders",
                        "incident",
                        "上海刷单清理",
                        AttributionCases.MONDAY,
                        AttributionCases.MONDAY.plusDays(2),
                        List.of("order_cnt"),
                        Map.of("area", List.of("华东")),
                        "样例",
                        0.9);
        AgentFixture f = fixture(List.of(), List.of(clue));
        addAov(f);
        new JdbcTemplate(f.warehouse)
                .update(
                        "UPDATE fct_trade_di SET order_cnt = order_cnt * 2 WHERE dt >= ? AND"
                                + " region_code = 'SH'",
                        AttributionCases.MONDAY);
        f.attribution(Mode.OFF);
        Run before = run(f, "为什么上周客单价下降了", steward);
        assertThat(before.conclusion()).doesNotContain("上海刷单清理");
        // 金额类复合指标按比例描述变化，不写百分点。
        assertThat(String.valueOf(before.report())).doesNotContain("百分点");
        f.attribution(Mode.ACTIVE);
        Run r = run(f, "为什么上周客单价下降了", steward);
        assertThat(r.conclusion())
                .contains("变化主要来自「订单数」")
                .contains("待验证线索", "上海刷单清理")
                .doesNotContain("主要原因", "可能原因");
        assertThat(parts(r).figures()).hasSize(6);
        assertThat(java.util.Objects.requireNonNull(r.review()).passed()).isTrue();
    }

    @Test
    void failuresFallBackToTheOriginalPlan() {
        Case c = sample("province");
        AgentFixture f = fixture(c.effects(), c.events());
        f.attribution(Mode.OFF);
        var original = run(f, c.question(), steward).ids();
        var outcomes = new ArrayList<Outcome>();
        // 没有权限引擎时查找事件必然抛出异常。
        f.agent.useAttributionGraph(
                new AttributionGraph(
                        Mode.ACTIVE, new EventMatcher(null, f.time), f.queries, outcomes::add));
        assertThat(run(f, c.question(), steward).ids()).isEqualTo(original);
        assertThat(outcomes).containsExactly(Outcome.FAILED);
    }

    @Test
    void ratioPartsKeepTheCaliberFiltersAndFieldPermissions() {
        AgentFixture f = fixture(List.of(), List.of());
        var model = f.semantics.current();
        var found = MetricParts.of(model, "pay_cvr", steward).orElseThrow();
        var filters = model.caliber("pay_cvr@v2").orElseThrow().filters();
        assertThat(found.model().caliber("part_numerator@v1").orElseThrow().filters())
                .isEqualTo(filters);
        assertThat(found.model().caliber("part_denominator@v1").orElseThrow().aggregation())
                .isEqualTo(new Aggregation(AggFunction.SUM, "visit_user_cnt"));
        assertThat(model.metric("part_numerator")).isEmpty();
        var sql =
                f.queries
                        .compile(
                                found.query(
                                        TimeSpec.TimeRange.relative("last_week", null),
                                        "wow",
                                        null),
                                found.model(),
                                DemoModel.analyst("bob", "华南"))
                        .sql();
        assertThat(sql).contains("is_test_account").contains("area");
        assertThat(MetricParts.of(model, "gmv", steward)).isEmpty();
    }

    /** 比率配置了半累加窗口时，分子和分母也按同一窗口取快照，否则相除后与指标本身对不上。 */
    @Test
    void ratioPartsKeepTheSnapshotWindow() {
        var model = fixture(List.of(), List.of()).semantics.current();
        var c = model.caliber("pay_cvr@v2").orElseThrow();
        var window =
                new NonAdditiveSpec("dt", NonAdditiveSpec.WindowChoice.MAX, List.of("channel"));
        var windowed =
                new MetricCaliber(
                        c.id(),
                        c.metric(),
                        c.version(),
                        c.dataset(),
                        c.aggregation(),
                        c.numerator(),
                        c.denominator(),
                        c.filters(),
                        c.timeField(),
                        c.additivity(),
                        c.scenario(),
                        c.effectiveFrom(),
                        c.effectiveTo(),
                        c.status(),
                        c.approver(),
                        c.expression(),
                        c.replaces(),
                        window,
                        null);
        var parts =
                MetricParts.of(
                                model.toBuilder()
                                        .version(model.version())
                                        .putCaliber(windowed)
                                        .build(),
                                "pay_cvr",
                                steward)
                        .orElseThrow()
                        .model();
        assertThat(parts.caliber("part_numerator@v1").orElseThrow().nonAdditive())
                .isEqualTo(window);
        assertThat(parts.caliber("part_denominator@v1").orElseThrow().nonAdditive())
                .isEqualTo(window);
    }
}

package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.chart.ChartSpec;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.plan.NodeStatus;
import io.staffos.agent.plan.TaskNode;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QueryResult;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Evidence;
import io.staffos.review.ReviewResult;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AgentServiceTest {
    private static final AgentFixture F = new AgentFixture();
    private final Scope alice = DemoModel.steward("alice");

    private List<SessionEvent> turn(String sessionId, String message, Scope scope) {
        long before = F.events.after(sessionId, 0).size();
        F.agent.ask(sessionId, message, scope);
        return F.events.after(sessionId, before);
    }

    private List<SessionEvent> preview(String sid, String question, Scope scope) {
        F.agent.proposeAttribution(sid, question, scope);
        return F.events.after(sid, 0);
    }

    private static List<String> types(List<SessionEvent> events) {
        return events.stream().map(SessionEvent::type).toList();
    }

    private static SessionEvent last(List<SessionEvent> events, String type) {
        List<SessionEvent> matching = events.stream().filter(e -> e.type().equals(type)).toList();
        assertThat(matching).as("events of type " + type).isNotEmpty();
        return matching.get(matching.size() - 1);
    }

    @Test
    void quickQuestionsTakeTheFastPath() {
        String sid = F.agent.createSession(alice, "问数").id();
        List<SessionEvent> events = turn(sid, "上周各大区GMV", alice);
        assertThat(types(events))
                .containsExactly(
                        EventType.USER_MESSAGE,
                        EventType.INTENT,
                        EventType.ANSWER,
                        EventType.TURN_DONE);
        Map<String, Object> answer = last(events, EventType.ANSWER).payload();
        assertThat((String) answer.get("text")).contains("华东");
        assertThat(((ChartSpec) answer.get("chart")).type()).isEqualTo("bar");
        assertThat(((QueryResult) answer.get("result")).rows()).hasSize(3);
    }

    @Test
    void rowPermissionsApplyToAnswers() {
        Scope south = DemoModel.analyst("bob", "华南");
        String sid = F.agent.createSession(south, "问数").id();
        QueryResult r =
                (QueryResult)
                        last(turn(sid, "上周各大区GMV", south), EventType.ANSWER)
                                .payload()
                                .get("result");
        assertThat(r.rows()).extracting(x -> x.get("area")).containsExactly("华南");
    }

    @Test
    void unclearQuestionsGetAClarification() {
        String sid = F.agent.createSession(alice, "问数").id();
        List<SessionEvent> events = turn(sid, "上周卖得怎么样", alice);
        assertThat(types(events)).contains(EventType.CLARIFICATION);
        assertThat(last(events, EventType.TURN_DONE).payload())
                .containsEntry("awaiting", "clarification");
    }

    @Test
    void unresolvedRequirementsEndTheTurnWithoutFigures() {
        for (String question : List.of("上周期末库存金额", "上周GMV利润率", "上周退款金额的退款原因数")) {
            String sid = F.agent.createSession(alice, "指标后的要求").id();
            var events = turn(sid, question, alice);
            assertThat(types(events))
                    .containsExactly(
                            EventType.USER_MESSAGE,
                            EventType.INTENT,
                            EventType.CLARIFICATION,
                            EventType.TURN_DONE);
            assertThat(last(events, EventType.CLARIFICATION).payload().get("options"))
                    .asList()
                    .isNotEmpty();
        }
    }

    @Test
    void attributionProposesAPlanRunsItAndPassesReview() {
        String sid = F.agent.createSession(alice, "归因").id();
        List<SessionEvent> proposed = turn(sid, "为什么上周华东GMV下滑了", alice);
        Map<String, Object> plan = last(proposed, EventType.PLAN_PROPOSED).payload();
        assertThat(plan)
                .containsEntry("skill", "anomaly-attribution")
                .containsEntry("requiresConfirmation", false)
                .containsEntry("adjustable", true);
        List<TaskNode> nodes = new java.util.ArrayList<>();
        if (plan.get("nodes") instanceof List<?> raw) {
            raw.forEach(n -> nodes.add((TaskNode) n));
        }
        // The question filters on 华东, so the area drill becomes a province drill.
        assertThat(nodes)
                .extracting(TaskNode::id)
                .containsExactly(
                        "confirm",
                        "drill:province",
                        "drill:channel",
                        "path:gmv",
                        "events",
                        "report");
        String planId = (String) plan.get("planId");
        List<SessionEvent> run = proposed;
        assertThat(types(run))
                .doesNotContain(EventType.PLAN_CONFIRMED)
                .contains(
                        EventType.NODE_STARTED,
                        EventType.NODE_DONE,
                        EventType.REPORT,
                        EventType.REVIEW,
                        EventType.TURN_DONE);
        assertThat(run)
                .filteredOn(e -> e.type().startsWith("node_"))
                .isNotEmpty()
                .allSatisfy(e -> assertThat(e.payload()).containsEntry("planId", planId));
        Map<String, Object> reportPayload = last(run, EventType.REPORT).payload();
        AnalysisReport report = (AnalysisReport) reportPayload.get("report");
        assertThat(report.conclusion()).contains("主要原因").contains("直播推流平台故障");
        assertThat(reportPayload.get("stepLineages"))
                .isInstanceOfSatisfying(
                        List.class,
                        steps -> {
                            assertThat(steps).hasSizeGreaterThanOrEqualTo(3);
                            @SuppressWarnings("unchecked")
                            Map<String, Object> first = (Map<String, Object>) steps.get(0);
                            assertThat(first).containsKey("nodeId").containsKey("lineage");
                        });
        ReviewResult review = (ReviewResult) last(run, EventType.REVIEW).payload().get("review");
        assertThat(review.verdict()).isEqualTo(ReviewResult.Verdict.PASS);
        assertThat(review.credibility()).isEqualTo(ReviewResult.Credibility.HIGH);
        assertThat(review.checkedFigures()).isGreaterThanOrEqualTo(5);
        assertThat(F.agent.plan(planId, alice).nodes())
                .allMatch(n -> n.status() == NodeStatus.DONE);

        // Editing a drill-down re-runs it and the report, nothing else.
        long before = F.events.after(sid, 0).size();
        F.agent.edit(planId, "drill:channel", Map.of("dimension", "area"), alice);
        List<String> rerun =
                F.events.after(sid, before).stream()
                        .filter(e -> e.type().equals(EventType.NODE_STARTED))
                        .map(e -> (String) e.payload().get("node"))
                        .toList();
        assertThat(rerun).containsExactly("drill:channel", "path:gmv", "report");
    }

    @Test
    void stopCancelsInFlightStepsAndNewAnalysisDoesNotOverwriteHistory() throws Exception {
        String sid = F.agent.createSession(alice, "停止").id();
        try (var sub =
                F.events.subscribe(
                        sid,
                        e -> {
                            if (e.type().equals(EventType.NODE_STARTED)
                                    && "drill:province".equals(e.payload().get("node"))) {
                                String id = (String) e.payload().get("planId");
                                F.agent.stop(id, alice);
                                assertThatThrownBy(() ->
                                                F.agent.reanalyze(id, null, alice, Runnable::run))
                                        .isInstanceOf(BiException.class);
                            }
                        })) {
            F.agent.ask(sid, "为什么上周华东GMV下滑了", alice);
        }
        var log = F.events.after(sid, 0);
        String id = (String) last(log, EventType.PLAN_PROPOSED).payload().get("planId");
        assertThat(types(log))
                .doesNotContain(EventType.REPORT, EventType.REVIEW, EventType.ANSWER)
                .containsOnlyOnce(
                        EventType.NODE_DONE, EventType.NODE_ABANDONED, EventType.TURN_DONE);
        assertThat(last(log, EventType.TURN_DONE).payload()).containsEntry("stopped", true);
        var original = F.agent.plan(id, alice).nodes();
        assertThat(original).filteredOn(n -> n.status() == NodeStatus.ABANDONED).hasSize(5);
        String next = F.agent.reanalyze(id, List.of("channel"), alice, Runnable::run);
        assertThat(next).isNotEqualTo(id);
        assertThat(F.agent.plan(next, alice).nodes())
                .extracting(TaskNode::id)
                .containsExactly("confirm", "drill:channel", "events", "report");
        assertThat(F.agent.plan(id, alice).nodes()).isEqualTo(original);
        assertThat(types(F.events.after(sid, log.size())))
                .containsOnlyOnce(EventType.REPORT, EventType.REVIEW);
    }

    @Test
    void reanalysisChecksCurrentScopeAndRetainsDatasetAndFilters() {
        String sid = F.agent.createSession(alice, "限定重跑").id();
        F.agent.ask(
                sid,
                "为什么上周华东GMV下滑了",
                alice,
                new AgentService.Ask(false, null, List.of("ds_trade")));
        var original = F.events.after(sid, 0);
        String id = (String) last(original, EventType.PLAN_PROPOSED).payload().get("planId");
        assertThatThrownBy(
                        () -> F.agent.reanalyze(id, null, DemoModel.guest("alice"), Runnable::run))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> F.agent.reanalyze(id, List.of("category"), alice, Runnable::run))
                .isInstanceOf(BiException.class);
        assertThat(F.events.after(sid, 0)).hasSize(original.size());
        String next = F.agent.reanalyze(id, List.of(), alice, Runnable::run);
        assertThat(F.agent.plan(next, alice).nodes())
                .extracting(TaskNode::id)
                .containsExactly("confirm", "events", "report");
        var repeated = F.events.after(sid, original.size());
        assertThat(last(repeated, EventType.USER_MESSAGE).payload().get("datasets"))
                .isEqualTo(last(original, EventType.USER_MESSAGE).payload().get("datasets"));
        assertThat(F.agent.plan(next, alice).node("confirm").summary())
                .isNotNull()
                .isEqualTo(F.agent.plan(id, alice).node("confirm").summary());
        assertThat(types(repeated)).containsOnlyOnce(EventType.REVIEW, EventType.REPORT);
    }

    @Test
    void usersCanAddDimensionsBeforeConfirming() {
        String sid = F.agent.createSession(alice, "归因").id();
        String planId =
                (String)
                        last(preview(sid, "上周GMV为什么下跌", alice), EventType.PLAN_PROPOSED)
                                .payload()
                                .get("planId");
        F.agent.confirm(planId, new PlanEdits(List.of("province"), List.of("drill:area")), alice);
        assertThat(F.agent.plan(planId, alice).nodes())
                .extracting(TaskNode::id)
                .containsExactly(
                        "confirm",
                        "drill:channel",
                        "path:gmv",
                        "events",
                        "report",
                        "drill:province");
        assertThat(F.agent.plan(planId, alice).node("report").dependsOn())
                .contains("drill:province");
        assertThat(F.agent.plan(planId, alice).node("path:gmv").dependsOn())
                .containsExactly("drill:channel", "drill:province");
    }

    /** 归因的每一步都用问题里的完整时间范围，本期总量与直接问数一致。 */
    @ParameterizedTest
    @CsvSource({
        "近3天, 2026-12-12, 2026-12-14",
        "近30天, 2026-11-15, 2026-12-14",
        "近两周, 2026-11-30, 2026-12-13",
        "近3个月, 2026-09-01, 2026-11-30",
        "上周, 2026-12-07, 2026-12-13",
        "12月1日到7日, 2026-12-01, 2026-12-07",
        "11月, 2026-11-01, 2026-11-30",
        "12月8日, 2026-12-08, 2026-12-08",
    })
    void attributionCoversTheWholePeriodAsked(String period, LocalDate start, LocalDate end) {
        String sid = F.agent.createSession(alice, "归因时间").id();
        List<SessionEvent> run = turn(sid, "为什么" + period + "GMV下滑了", alice);
        List<SessionEvent> done =
                run.stream().filter(e -> e.type().equals(EventType.NODE_DONE)).toList();
        assertThat(done)
                .filteredOn(e -> e.payload().containsKey("lineage"))
                .isNotEmpty()
                .allSatisfy(e -> {
                    var time = ((Lineage) e.payload().get("lineage")).resolvedTime();
                    assertThat(time).isNotNull();
                    assertThat(time.start()).isEqualTo(start);
                    assertThat(time.end()).isEqualTo(end);
                });
        assertThat(done)
                .filteredOn(e -> "event_recall".equals(e.payload().get("tool")))
                .allSatisfy(e ->
                        assertThat(((Evidence) e.payload().get("evidence")).source())
                                .isEqualTo("events:" + start + ".." + end));

        String asked = F.agent.createSession(alice, "直接问数").id();
        QueryResult direct =
                (QueryResult)
                        last(turn(asked, period + "GMV", alice), EventType.ANSWER)
                                .payload()
                                .get("result");
        Evidence confirm = (Evidence) done.getFirst().payload().get("evidence");
        assertThat(((Number) confirm.rows().getFirst().get("current")).doubleValue())
                .isEqualTo(((Number) direct.rows().getFirst().get("gmv")).doubleValue());
    }

    @Test
    void attributionStatesRollingPeriodsAsDates() {
        String sid = F.agent.createSession(alice, "归因时间").id();
        String text =
                (String)
                        last(turn(sid, "为什么近30天GMV下滑了", alice), EventType.ANSWER)
                                .payload()
                                .get("text");
        assertThat(text)
                .contains("近30天（2026-11-15 ~ 2026-12-14）", "对比期（2026-10-16 ~ 2026-11-14）", "环比上期")
                .doesNotContain("近 N 天");
    }

    @Test
    void attributionOverCalendarDatesComparesWithTheDaysJustBefore() {
        String sid = F.agent.createSession(alice, "归因日期").id();
        List<SessionEvent> run = turn(sid, "为什么12月1日到7日GMV下滑了", alice);
        assertThat((String) last(run, EventType.ANSWER).payload().get("text"))
                .contains("2026年12月1日至2026年12月7日", "对比期（2026-11-24 ~ 2026-11-30）", "环比上期");
        String month = F.agent.createSession(alice, "归因月份").id();
        assertThat(
                        (String)
                                last(turn(month, "为什么11月GMV下滑了", alice), EventType.ANSWER)
                                        .payload()
                                        .get("text"))
                .contains("2026年11月", "2026-10-01 ~ 2026-10-31", "月环比");
    }

    /** 改用相对时间后不能留下原来的起止日期，反过来也一样。 */
    @Test
    void aStepHasEitherDatesOrARelativePeriod() {
        var step =
                new TaskNode(
                        "confirm",
                        "confirm",
                        "确认变化",
                        "metric_change",
                        Map.of("metric", "gmv", "start", "2026-12-01", "end", "2026-12-07"),
                        List.of(),
                        io.staffos.agent.plan.NodeStatus.TODO,
                        null,
                        null);
        var graph = new io.staffos.agent.plan.TaskGraph("p", "anomaly-attribution", List.of(step));
        graph.edit("confirm", Map.of("range", "last_n_days", "n", 7));
        assertThat(graph.node("confirm").params()).containsOnlyKeys("metric", "range", "n");
        graph.edit("confirm", Map.of("start", "2026-12-02", "end", "2026-12-03"));
        assertThat(graph.node("confirm").params()).containsOnlyKeys("metric", "start", "end");
        for (var dates :
                List.of(
                        Map.<String, Object>of("start", "2026-12-07"),
                        Map.<String, Object>of("start", "2026-12-07", "end", "2026-12-01"),
                        Map.<String, Object>of("start", "昨天", "end", "今天"))) {
            var call = new io.staffos.agent.tool.ToolCall("confirm", dates, alice, null, Map.of());
            assertThatThrownBy(call::range)
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("时间范围");
        }
    }

    /** 演示数据从 2026-08-17 开始，近 3 个月的上一期只有半个月，不能当作大涨。 */
    @Test
    void aBaselineBeforeTheDataBeginsIsNotCompared() {
        String sid = F.agent.createSession(alice, "对比期不完整").id();
        List<SessionEvent> run = turn(sid, "为什么近3个月GMV下滑了", alice);
        assertThat(types(run)).contains(EventType.NODE_ABANDONED).doesNotContain(EventType.REPORT);
        assertThat((String) last(run, EventType.ANSWER).payload().get("text"))
                .contains("2026-06-01 ~ 2026-08-31", "从 2026-08-17 才有数据", "无法判断变化")
                .doesNotContain("%");

        String asked = F.agent.createSession(alice, "对比期不完整").id();
        assertThat(
                        (String)
                                last(turn(asked, "近3个月GMV环比", alice), EventType.ANSWER)
                                        .payload()
                                        .get("text"))
                .contains("从 2026-08-17 才有数据", "仅供参考");
        String older = F.agent.createSession(alice, "没有对比期").id();
        assertThat(
                        (String)
                                last(turn(older, "近4个月订单数环比", alice), EventType.ANSWER)
                                        .payload()
                                        .get("text"))
                .contains("2026-04-01 ~ 2026-07-31", "没有数据");
        String complete = F.agent.createSession(alice, "对比期完整").id();
        assertThat(
                        (String)
                                last(turn(complete, "近30天GMV环比", alice), EventType.ANSWER)
                                        .payload()
                                        .get("text"))
                .contains("GMV 环比上期")
                .doesNotContain("才有数据", "没有数据");
    }

    /** 修复前保存的计划没有天数，重新执行时必须报错，不能按 1 天计算。 */
    @Test
    void aRollingPeriodWithoutItsCountIsRejected() {
        for (Object n : java.util.Arrays.asList(null, "${n}", 0, 3661)) {
            Map<String, Object> params = new java.util.HashMap<>(Map.of("range", "last_n_days"));
            if (n != null) {
                params.put("n", n);
            }
            var call = new io.staffos.agent.tool.ToolCall("confirm", params, alice, null, Map.of());
            assertThatThrownBy(call::range)
                    .as(String.valueOf(n))
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("时间范围");
        }
    }

    @Test
    void flatChangesStopThePlanEarly() {
        String sid = F.agent.createSession(alice, "归因").id();
        String planId =
                (String)
                        last(turn(sid, "为什么上周华南GMV下滑了", alice), EventType.PLAN_PROPOSED)
                                .payload()
                                .get("planId");
        List<SessionEvent> run = F.events.after(sid, 0);
        assertThat(last(run, EventType.NODE_ABANDONED).payload())
                .containsEntry("planId", planId)
                .containsKey("nodes");
        assertThat(types(run)).contains(EventType.NODE_ABANDONED).doesNotContain(EventType.REPORT);
        assertThat((String) last(run, EventType.ANSWER).payload().get("text")).contains("变化不显著");
    }

    @Test
    void weeklyReportsKeepRegionalEvidenceWithinTheReadersScope() {
        for (String dim : List.of("area", "channel")) {
            var options =
                    Map.<String, Object>of("metrics", List.of("gmv"), "dimensions", List.of(dim));
            var south =
                    F.agent.runSkill(
                            "weekly-business-report", options, DemoModel.analyst("bob", "华南"));
            assertThat(south.report().conclusion())
                    .contains("变化不显著")
                    .doesNotContain("主要原因", "可能原因");
            assertThat(south.report().toString() + south.nodes())
                    .doesNotContain("华东", "INC-2041", "直播推流平台故障");
            assertThat(south.review().passed()).isTrue();
            var east =
                    F.agent.runSkill(
                            "weekly-business-report", options, DemoModel.analyst("alice", "华东"));
            // 故障涉及大区和渠道，只拆一个维度时还不能确认。
            assertThat(east.report().conclusion())
                    .contains("可能原因：同期有「直播推流平台故障", "还没有按它涉及的全部维度拆解")
                    .doesNotContain("主要原因");
            assertThat(east.review().passed()).isTrue();
        }
        var both =
                F.agent.runSkill(
                        "weekly-business-report",
                        Map.of("metrics", List.of("gmv"), "dimensions", List.of("area", "channel")),
                        DemoModel.analyst("alice", "华东"));
        assertThat(both.report().conclusion()).contains("INC-2041", "主要原因");
        assertThat(both.review().passed()).isTrue();
    }

    @Test
    void eventRecallEnforcesRowAccessEvenWithoutQuestionFilters() {
        var recall =
                new io.staffos.agent.tool.EventRecallTool(
                        F.semantics, F.time, new io.staffos.query.acl.PermissionEngine());
        for (var who : List.of(DemoModel.analyst("bob", "华南"), DemoModel.analyst("empty"))) {
            var result =
                    recall.run(
                            new io.staffos.agent.tool.ToolCall(
                                    "events",
                                    Map.of("metric", "gmv", "range", "last_week"),
                                    who,
                                    null,
                                    Map.of()));
            assertThat(result.evidence().rows()).isEmpty();
            assertThat(result.summary()).doesNotContain("华东", "直播推流平台故障");
        }
    }

    @Test
    void anIncidentInAnExcludedAreaIsNotRecalled() {
        var recall =
                new io.staffos.agent.tool.EventRecallTool(
                        F.semantics, F.time, new io.staffos.query.acl.PermissionEngine());
        for (String op : List.of("eq", "ne")) {
            var area = io.staffos.query.protocol.FilterNode.leaf("area", op, "华东");
            var result =
                    recall.run(
                            new io.staffos.agent.tool.ToolCall(
                                    "events", Map.of("metric", "gmv"), alice, area, Map.of()));
            assertThat(result.evidence().rows().isEmpty()).as(op).isEqualTo(op.equals("ne"));
        }
    }

    @Test
    void anIncidentCannotExplainGrowthOrAnInsignificantChange() {
        var recall =
                new io.staffos.agent.tool.EventRecallTool(
                        F.semantics, F.time, new io.staffos.query.acl.PermissionEngine());
        for (double change : List.of(0.18, -0.001)) {
            var upstream =
                    new io.staffos.agent.tool.ToolOutput(
                            "对比",
                            null,
                            Map.of("metric", "gmv", "change", change, "significant", change > 0),
                            false);
            var result =
                    recall.run(
                            new io.staffos.agent.tool.ToolCall(
                                    "events",
                                    Map.of("metric", "gmv"),
                                    alice,
                                    null,
                                    Map.of("kpi:gmv", upstream)));
            assertThat(result.evidence().rows()).isEmpty();
        }
    }

    /** 日报看昨天并与上周同一天比较，月报看上月并与再上一个月比较。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "day, 经营日报, 2026-12-14, 2026-12-14, 2026-12-07",
        "month, 经营月报, 2026-11-01, 2026-11-30, 2026-10-01"
    })
    void reportsCoverADayOrAMonth(
            String period, String title, String start, String end, String before) {
        SkillRun run =
                F.agent.runSkill(
                        "weekly-business-report",
                        Map.of(
                                "period",
                                period,
                                "metrics",
                                List.of("gmv"),
                                "dimensions",
                                List.of("channel")),
                        alice);
        assertThat(run.nodes()).allMatch(n -> n.status() == NodeStatus.DONE);
        assertThat(run.report().title()).isEqualTo(title);
        assertThat(run.report().evidence())
                .isNotEmpty()
                .allSatisfy(e -> assertThat(e.period()).hasToString(start + " ~ " + end));
        assertThat(run.review().passed()).isTrue();
        var lineage =
                (io.staffos.query.result.Lineage)
                        new io.staffos.agent.tool.MetricChangeTool(F.queries, 0.03, 0.002)
                                .run(
                                        new io.staffos.agent.tool.ToolCall(
                                                "kpi",
                                                run.nodes().getFirst().params(),
                                                alice,
                                                null,
                                                Map.of()))
                                .data()
                                .get("lineage");
        var base = lineage.resolvedTime().compare().values().iterator().next();
        assertThat(base.start()).hasToString(before);
    }

    @Test
    void theQuestionSaysWhichReport() {
        String sid = F.agent.createSession(alice, "日报").id();
        assertThat(review(turn(sid, "昨天GMV按渠道生成日报", alice)).passed()).isTrue();
        assertThat(review(turn(sid, "上月GMV按渠道生成经营月报", alice)).passed()).isTrue();
        assertThat(ReportPeriod.asked("12月7日到12月13日报告")).isEqualTo(ReportPeriod.WEEK);
        assertThat(ReportPeriod.asked("上月报废数量报告")).isEqualTo(ReportPeriod.WEEK);
        assertThatThrownBy(() ->
                        F.agent.runSkill("weekly-business-report", Map.of("period", "year"), alice))
                .hasMessageContaining("日报、周报和月报");
    }

    /** 数据还没到时不能写成 0 和下降 100%。 */
    @Test
    void aPeriodWithoutDataIsSaidNotCountedAsZero() {
        AgentFixture f = new AgentFixture();
        new org.springframework.jdbc.core.JdbcTemplate(f.warehouse)
                .update("DELETE FROM fct_trade_di WHERE dt = DATE '2026-12-14'");
        SkillRun run =
                f.agent.runSkill(
                        "weekly-business-report",
                        Map.of(
                                "period",
                                "day",
                                "metrics",
                                List.of("gmv"),
                                "dimensions",
                                List.of("channel")),
                        alice);
        assertThat(run.report().conclusion())
                .contains("昨天GMV没有数据，无法判断变化")
                .doesNotContain("100", "为 0");
        assertThat(run.report().claims().toString()).doesNotContain("贡献了", "100.0%");
        assertThat(run.review().passed()).isTrue();
    }

    /** 周报固定统计上周。问题要求别的日期时，审查必须指出报告答非所问。 */
    @Test
    void aReportOverOtherDatesThanAskedFailsReview() {
        String sid = F.agent.createSession(alice, "周报日期").id();
        ReviewResult other = review(turn(sid, "本月GMV按渠道生成经营周报", alice));
        assertThat(other.verdict()).isEqualTo(ReviewResult.Verdict.FAIL);
        assertThat(other.issues())
                .extracting(ReviewResult.Issue::problem)
                .anySatisfy(p ->
                        assertThat(p)
                                .contains("2026-12-07 ~ 2026-12-13", "2026-12-01 ~ 2026-12-15"));
        assertThat(review(turn(sid, "上周GMV按渠道生成经营周报", alice)).passed()).isTrue();
        assertThat(review(turn(sid, "12月7日到12月13日GMV按渠道生成经营周报", alice)).passed()).isTrue();
    }

    /** 用户改了某一步的日期后不再与原问题比较，但各步仍须统计同一段时间。 */
    @Test
    void editingOneStepToOtherDatesFailsReview() {
        String sid = F.agent.createSession(alice, "改日期").id();
        var run = turn(sid, "为什么上周GMV下滑了", alice);
        assertThat(review(run).passed()).isTrue();
        String planId = (String) last(run, EventType.PLAN_PROPOSED).payload().get("planId");
        long before = F.events.after(sid, 0).size();
        F.agent.edit(planId, "drill:channel", Map.of("range", "last_month"), alice);
        ReviewResult mixed = review(F.events.after(sid, before));
        assertThat(mixed.verdict()).isEqualTo(ReviewResult.Verdict.FAIL);
        assertThat(mixed.issues())
                .extracting(ReviewResult.Issue::problem)
                .anySatisfy(p -> assertThat(p).contains("时间范围不一致", "2026-11-01 ~ 2026-11-30"));
    }

    private static ReviewResult review(List<SessionEvent> events) {
        return (ReviewResult) last(events, EventType.REVIEW).payload().get("review");
    }

    @Test
    void automaticReportsCannotBeConfirmedAgain() {
        String sid = F.agent.createSession(alice, "自动周报").id();
        var events = turn(sid, "上周GMV按渠道生成经营周报", alice);
        var plan = last(events, EventType.PLAN_PROPOSED).payload();
        assertThat(plan).containsEntry("requiresConfirmation", false);
        String id = (String) plan.get("planId");
        assertThatThrownBy(() -> F.agent.confirm(id, PlanEdits.NONE, alice))
                .isInstanceOf(BiException.class);
        assertThat(F.events.after(sid, 0)).hasSize(events.size());
    }

    @Test
    void concurrentConfirmationWritesOneReportAndOneReview() throws Exception {
        String sid = F.agent.createSession(alice, "并发确认").id();
        String id =
                (String)
                        last(preview(sid, "为什么上周华东GMV下滑了", alice), EventType.PLAN_PROPOSED)
                                .payload()
                                .get("planId");
        try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var gate = new java.util.concurrent.CountDownLatch(1);
            var jobs =
                    java.util.stream.IntStream.range(0, 6)
                            .mapToObj(i ->
                                    workers.submit(() -> {
                                        gate.await();
                                        try {
                                            F.agent.confirm(id, PlanEdits.NONE, alice);
                                            return true;
                                        } catch (BiException ex) {
                                            assertThat(ex.code()).isEqualTo(ErrorCode.CONFLICT);
                                            return false;
                                        }
                                    }))
                            .toList();
            gate.countDown();
            int accepted = 0;
            for (var job : jobs) {
                if (job.get()) {
                    accepted++;
                }
            }
            assertThat(accepted).isEqualTo(1);
        }
        for (String type : List.of(EventType.PLAN_CONFIRMED, EventType.REPORT, EventType.REVIEW)) {
            assertThat(types(F.events.after(sid, 0))).filteredOn(type::equals).hasSize(1);
        }
    }

    @Test
    void aRejectedSubmissionCanBeRetriedWithoutChangingThePlan() {
        String sid = F.agent.createSession(alice, "重试确认").id();
        String id =
                (String)
                        last(preview(sid, "为什么上周华东GMV下滑了", alice), EventType.PLAN_PROPOSED)
                                .payload()
                                .get("planId");
        assertThatThrownBy(() ->
                        F.agent.confirm(
                                id,
                                PlanEdits.NONE,
                                alice,
                                r -> {
                                    throw new java.util.concurrent.RejectedExecutionException();
                                }))
                .isInstanceOf(java.util.concurrent.RejectedExecutionException.class);
        F.agent.confirm(id, PlanEdits.NONE, alice);
        assertThat(types(F.events.after(sid, 0)))
                .containsOnlyOnce(EventType.PLAN_CONFIRMED, EventType.REPORT, EventType.REVIEW);
    }

    @Test
    void scheduledReportsRunWithoutConfirmationAndAreReviewed() {
        SkillRun run = F.agent.runSkill("weekly-business-report", Map.of(), alice);
        assertThat(run.nodes()).allMatch(n -> n.status() == NodeStatus.DONE);
        assertThat(run.report()).isNotNull();
        assertThat(run.report().claims()).hasSizeGreaterThanOrEqualTo(4);
        assertThat(run.review().verdict()).isEqualTo(ReviewResult.Verdict.PASS);
        assertThatThrownBy(() -> F.agent.runSkill("anomaly-attribution", Map.of(), alice))
                .hasMessageContaining("会话");
    }

    @Test
    void anAlertIsExplainedWithoutASessionAndEventsStayUnverified() {
        int sessions = F.agent.sessions(alice).size();
        SkillRun run =
                F.agent.attribute("gmv", "last_week", "wow", Map.of("area", List.of("华东")), alice);
        assertThat(run.review().passed()).isTrue();
        // 与会话中的归因同一口径，只是不把同期事件写成原因。
        assertThat(run.report().conclusion())
                .contains("GMV", "变化集中在「", "「直播」", "同期发生，待核实：「直播推流平台故障")
                .doesNotContain("主要原因", "可能原因");
        assertThat(run.report().evidence())
                .allMatch(e ->
                        e.period() == null || e.period().start().getDayOfWeek().getValue() == 1);
        assertThat(F.agent.sessions(alice)).hasSize(sessions);
    }

    @Test
    void anAlertIsExplainedWithTheRecipientsOwnRows() {
        Scope south = DemoModel.analyst("south", "华南");
        SkillRun all = F.agent.attribute("gmv", "last_week", "wow", Map.of(), alice);
        SkillRun run = F.agent.attribute("gmv", "last_week", "wow", Map.of(), south);
        assertThat(all.report()).isNotNull();
        // 华南没有明显变化：停在第一步，没有结论，也看不到华东的事件。
        assertThat(run.report()).isNull();
        assertThat(run.review()).isNull();
        assertThat(run.nodes().toString()).contains("变化不显著").doesNotContain("直播推流平台故障");
    }

    @Test
    void eventsReplayFromAnySequenceNumber() {
        String sid = F.agent.createSession(alice, "回放").id();
        List<SessionEvent> live = new ArrayList<>();
        try (AutoCloseable sub = F.events.subscribe(sid, live::add)) {
            F.agent.ask(sid, "本月GMV", alice);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        List<SessionEvent> all = F.events.after(sid, 0);
        assertThat(live).isEqualTo(all);
        assertThat(all).extracting(SessionEvent::seq).containsExactly(1L, 2L, 3L, 4L);
        assertThat(F.events.after(sid, 2)).extracting(SessionEvent::seq).containsExactly(3L, 4L);
    }

    @Test
    void sessionsBelongToTheirOwner() {
        String sid = F.agent.createSession(alice, "私有").id();
        Scope bob = DemoModel.analyst("bob", "华东");
        assertThatThrownBy(() -> F.agent.ask(sid, "上周GMV", bob))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
        assertThat(F.agent.sessions(alice)).extracting(Session::id).contains(sid);
        assertThat(F.agent.sessions(bob)).extracting(Session::id).doesNotContain(sid);
    }

    @Test
    void engineErrorsBecomeErrorEvents() {
        Scope guest = DemoModel.guest("g");
        String sid = F.agent.createSession(guest, "无权限").id();
        List<SessionEvent> events = turn(sid, "上周GMV", guest);
        assertThat(last(events, EventType.ERROR).payload())
                .containsEntry("code", "PERMISSION_DENIED");
        assertThat(last(events, EventType.ERROR).payload().toString())
                .contains("权限")
                .doesNotContain("pay_amount", "ds_trade");
    }

    @Test
    void analysisAndReportsRespectSelectedData() {
        String sid = F.agent.createSession(alice, "限定归因").id();
        var ask = new AgentService.Ask(false, null, List.of("ds_inventory"));
        F.agent.ask(sid, "为什么上周GMV下降了", alice, ask);
        assertThat(types(F.events.after(sid, 0)))
                .contains(EventType.OUT_OF_SCOPE)
                .doesNotContain(EventType.PLAN_PROPOSED);
        F.agent.ask(sid, "为什么上周期末库存下降了", alice, ask);
        var plan = last(F.events.after(sid, 0), EventType.PLAN_PROPOSED);
        assertThat(plan.payload().get("nodes").toString())
                .contains("drill:category")
                .doesNotContain("drill:channel");
        var report =
                F.agent.runSkill(
                        "weekly-business-report",
                        Map.of(
                                "template",
                                "summary",
                                "metrics",
                                List.of("order_cnt"),
                                "title",
                                "订单简报"),
                        alice);
        assertThat(report.report().title()).isEqualTo("订单简报");
        assertThat(report.nodes())
                .extracting(n -> n.id())
                .containsExactly("kpi:order_cnt", "report");
        assertThatThrownBy(() ->
                        F.agent.runSkill(
                                "weekly-business-report",
                                Map.of(
                                        "metrics",
                                        List.of("gmv"),
                                        "dimensions",
                                        List.of("category")),
                                alice))
                .hasMessageContaining("维度");
    }

    @Test
    void emptyDatasetIsRejectedBeforeCreatingATurn() {
        AgentFixture f = new AgentFixture();
        f.semantics.update(b -> b.removeMetric("stock_qty"));
        String sid = f.agent.createSession(alice, "空数据集").id();
        for (var keys : List.of(List.of("ds_inventory"), List.of("ds_trade", "ds_inventory"))) {
            assertThatThrownBy(() ->
                            f.agent.ask(
                                    sid,
                                    "为什么上周期末库存下降了",
                                    alice,
                                    new AgentService.Ask(false, null, keys)))
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("暂无可用指标")
                    .hasMessageContaining("切换数据集");
        }
        assertThat(f.events.after(sid, 0)).isEmpty();
    }

    @Test
    void unavailableGroupingDoesNotBecomeAnUnfilteredTotal() {
        String sid = F.agent.createSession(alice, "不兼容维度").id();
        F.agent.ask(
                sid, "上周GMV，按品类拆开", alice, new AgentService.Ask(false, null, List.of("ds_trade")));
        var history = F.events.after(sid, 0);
        assertThat(types(history))
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER, EventType.ERROR);
        assertThat(last(history, EventType.CLARIFICATION).payload().toString())
                .contains("「GMV」没有「品类」维度");
    }

    @Test
    void questionsCanBeLimitedToChosenDatasets() {
        String sid = F.agent.createSession(alice, "限定").id();
        AgentService.Ask inventory = new AgentService.Ask(false, null, List.of("ds_inventory"));
        long before = F.events.after(sid, 0).size();
        F.agent.ask(sid, "上周各大区期末库存", alice, inventory);
        List<SessionEvent> ok = F.events.after(sid, before);
        assertThat(last(ok, EventType.USER_MESSAGE).payload().get("datasets"))
                .isEqualTo(List.of(Map.of("key", "ds_inventory", "name", "库存日快照")));
        assertThat(types(ok)).contains(EventType.ANSWER);

        before = F.events.after(sid, 0).size();
        F.agent.ask(sid, "上周GMV", alice, inventory);
        List<SessionEvent> outside = F.events.after(sid, before);
        Map<String, Object> p = last(outside, EventType.OUT_OF_SCOPE).payload();
        assertThat((String) p.get("text")).contains("GMV");
        assertThat(p).containsEntry("question", "上周GMV");
        assertThat(types(outside)).doesNotContain(EventType.ANSWER);
    }

    @Test
    void limitingToUnknownOrTooManyDatasetsIsRefused() {
        assertThatThrownBy(() -> F.agent.limitedTo(List.of("ds_nope"), alice))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("ds_nope");
        assertThatThrownBy(() -> F.agent.limitedTo(List.of("a", "b", "c", "d"), alice))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("最多");
    }

    @Test
    void sessionsCanBePinnedRenamedAndDeleted() {
        Scope carol = DemoModel.analyst("carol", "华东");
        String first = F.agent.createSession(carol, "第一个").id();
        String second = F.agent.createSession(carol, "第二个").id();
        F.agent.ask(first, "上周GMV", carol);

        Session pinned = F.agent.updateSession(first, carol, " 置顶的 ", true);
        assertThat(pinned.title()).isEqualTo("置顶的");
        assertThat(F.agent.sessions(carol)).extracting(Session::id).startsWith(first, second);
        assertThat(F.agent.updateSession(first, carol, null, false).title()).isEqualTo("置顶的");
        assertThatThrownBy(() -> F.agent.updateSession(first, carol, "  ", null))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> F.agent.deleteSession(first, alice))
                .isInstanceOf(BiException.class);

        F.agent.deleteSession(first, carol);
        assertThat(F.agent.sessions(carol)).extracting(Session::id).containsExactly(second);
        assertThat(F.events.after(first, 0)).isEmpty();
    }
}

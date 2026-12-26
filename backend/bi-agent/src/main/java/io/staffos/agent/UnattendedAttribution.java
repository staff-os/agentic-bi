package io.staffos.agent;

import io.staffos.agent.nlq.Extra;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.plan.Planner;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.tool.ToolOutput;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.QueryQuality;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Period;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.SkillRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/** 没有会话时的归因，供告警使用。问题由告警规则给出，不经过问句解析；事件只写成同期发生，审查时核对统计日期。 */
final class UnattendedAttribution {
    static final String SKILL = "anomaly-attribution";

    private final SemanticRepository semantics;
    private final QueryService queries;
    private final ReportPlanning planning;
    private final SkillRegistry skills;
    private final PlanExecutor executor;
    private final Reviews reviews;
    private final Planner planner = new Planner();

    UnattendedAttribution(
            SemanticRepository semantics,
            QueryService queries,
            ReportPlanning planning,
            SkillRegistry skills,
            PlanExecutor executor,
            Reviews reviews) {
        this.semantics = semantics;
        this.queries = queries;
        this.planning = planning;
        this.skills = skills;
        this.executor = executor;
        this.reviews = reviews;
    }

    SkillRun run(
            String metric,
            String range,
            String compare,
            Map<String, List<String>> where,
            Scope scope) {
        QuestionFrame frame =
                new QuestionFrame(
                        List.of(metric),
                        List.of(),
                        where,
                        Map.of(),
                        List.of(),
                        null,
                        range,
                        null,
                        null,
                        compare,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        Extra.NONE);
        var skill = skills.skill(SKILL).orElseThrow();
        Map<String, Object> vars =
                planning.variables(skill, frame, semantics.current(scope), scope, Map.of());
        TaskGraph graph = planner.plan(skill, vars);
        graph.edit("report", Map.of("kind", "alert"));
        Map<String, ToolOutput> outputs = new ConcurrentHashMap<>();
        executor.run(graph, outputs, scope, frame.filterNode(), PlanRunner.SILENT);
        var checks = ToolOutput.checks(outputs);
        requireQuality(queries.recheck(scope, checks));
        AnalysisReport report = PlanRunner.report(outputs);
        var asked = queries.period(TimeRange.relative(range, null));
        var review =
                reviews.review(
                        Reviews.Entry.ALERT,
                        report,
                        outputs,
                        frame.filterNode(),
                        new Period(asked.start(), asked.end()));
        var quality = queries.recheck(scope, checks);
        requireQuality(quality);
        return new SkillRun(graph.id(), graph.nodes(), report, review, quality);
    }

    private static void requireQuality(@Nullable QueryQuality quality) {
        if (quality != null && quality.held()) {
            throw new io.staffos.common.BiException(
                    io.staffos.common.ErrorCode.INVALID_QUERY, quality.note());
        }
    }
}

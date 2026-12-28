package io.staffos.agent;

import io.staffos.agent.chart.AnswerWriter;
import io.staffos.agent.chart.ChartAdvisor;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.Suggestions;
import io.staffos.agent.nlq.TableFollowUp;
import io.staffos.agent.tool.Baseline;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Outcome;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.SemanticModel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 把一次查询的结果整理成回答事件的内容。 */
final class Answers {
    private final QueryService queries;
    private final ReportPlanning planning;
    private final Suggestions suggestions;
    private final ChartAdvisor charts = new ChartAdvisor();
    private final AnswerWriter answers = new AnswerWriter();

    Answers(QueryService queries, ReportPlanning planning, Suggestions suggestions) {
        this.queries = queries;
        this.planning = planning;
        this.suggestions = suggestions;
    }

    Map<String, Object> answered(
            String message,
            ParseOutcome.Understood u,
            QueryResult r,
            SemanticModel model,
            Scope scope,
            DatasetChoices.@Nullable Reply picked) {
        // 普通问数在质量异常时仍交付受权数值，仅自动结论需要暂停。
        OperationContext.outcome(r.rowCount() == 0 ? Outcome.EMPTY : Outcome.DATA);
        Map<String, Object> payload = new LinkedHashMap<>();
        boolean table = "table".equals(u.source()) || "table-model".equals(u.source());
        payload.put(
                "text",
                u.query().detailRows()
                        ? "按原始记录返回 " + r.rowCount() + " 行明细，未合并相同值。"
                        : answers.write(
                                        r,
                                        u.query(),
                                        queries,
                                        scope,
                                        !u.frame().thresholds().isEmpty())
                                + Baseline.note(queries, u.query(), r, model, scope));
        DatasetChoices.Used used = picked == null ? null : picked.used();
        if (used != null) {
            payload.put("dataset", used.toMap());
        }
        payload.put("understood", u.frame().understood());
        payload.put("source", u.source());
        if (u.engine() != null) {
            payload.put("engine", u.engine());
        }
        payload.put("query", u.query());
        payload.put("result", withSqlVisibility(r, scope));
        payload.put("chart", charts.advise(r, u.query()));
        QuestionFrame frame = u.frame();
        if (u.query().metrics().stream().anyMatch(m -> m.projection() != null)
                || u.query().needsFullCalculation()) {
            payload.put("standalone", message);
            payload.put("conditions", List.of());
            payload.put("suggestions", List.of());
            return payload;
        }
        // 不能由问数帧完整还原的结果不保存，避免下一轮丢失限制。
        QuestionFrame next =
                table
                        ? TableFollowUp.of(u, model, scope)
                        : !u.query().detailRows() || frame.extra().detail() != null ? frame : null;
        if (next != null) {
            payload.put("frame", next.toMap());
        }
        payload.put("standalone", table ? message : FrameText.standalone(frame, model));
        payload.put("conditions", FrameText.conditions(frame, model));
        ParseOutcome.FollowUp followUp = u.followUp();
        if (followUp != null) {
            payload.put("followUp", followUp);
        }
        var check = r.quality();
        payload.put(
                "suggestions",
                table || u.query().detailRows() || check != null && check.held()
                        ? List.of()
                        : suggestions.forAnswer(
                                frame, model, scope, f -> planning.answerable(f, model, scope)));
        return payload;
    }

    private static QueryResult withSqlVisibility(QueryResult r, Scope scope) {
        if (scope.hasRole("sql_explorer")) {
            return r;
        }
        return new QueryResult(
                r.status(),
                r.columns(),
                r.rows(),
                r.total(),
                r.rowCount(),
                r.truncated(),
                r.resultId(),
                r.lineage().withoutSqlParams(),
                r.warnings(),
                r.cached(),
                "",
                r.freshness(),
                r.quality(),
                r.executedAt());
    }
}

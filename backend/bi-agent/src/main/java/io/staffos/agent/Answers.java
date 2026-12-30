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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
            QueryService.Answer answer,
            SemanticModel model,
            Scope scope,
            DatasetChoices.@Nullable Reply picked) {
        var r = answer.result();
        // 普通问数在质量异常时仍交付受权数值，仅自动结论需要暂停。
        OperationContext.outcome(r.rowCount() == 0 ? Outcome.EMPTY : Outcome.DATA);
        Map<String, Object> payload = new LinkedHashMap<>();
        boolean table = "table".equals(u.source()) || "table-model".equals(u.source());
        DatasetChoices.Used used = picked == null ? null : picked.used();
        if (used != null) {
            payload.put("dataset", used.toMap());
        }
        QuestionFrame frame = appliedFrame(u, answer, payload);
        boolean skipDetails =
                u.query().metrics().stream().anyMatch(m -> m.projection() != null)
                        || u.query().needsFullCalculation();
        var check = r.quality();
        boolean needSuggestions =
                !skipDetails
                        && !table
                        && !u.query().detailRows()
                        && !(check != null && check.held());
        var resolvedTime = r.lineage().resolvedTime();
        boolean needBaseline =
                !u.query().detailRows()
                        && resolvedTime != null
                        && !resolvedTime.compare().isEmpty();
        Extras extras = extras(u, r, frame, model, scope, needBaseline, needSuggestions);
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
                                + extras.baselineNote());
        payload.put("understood", frame.understood());
        payload.put("source", u.source());
        if (u.engine() != null) {
            payload.put("engine", u.engine());
        }
        payload.put("query", u.query());
        payload.put("result", withSqlVisibility(r, scope));
        payload.put("chart", charts.advise(r, u.query()));
        if (skipDetails) {
            payload.put("standalone", message);
            payload.put("conditions", List.of());
            payload.put("suggestions", List.of());
            return payload;
        }
        // 不能由问数帧完整还原的结果不保存，避免下一轮丢失限制。
        QuestionFrame next = reusable(u, frame, table, model, scope);
        if (next != null) {
            payload.put("frame", next.toMap());
        }
        // 独立问句保留用户要求，执行依据和后续追问单独携带已决定的周期。
        payload.put("standalone", table ? message : FrameText.standalone(u.frame(), model));
        payload.put("conditions", FrameText.conditions(frame, model));
        ParseOutcome.FollowUp followUp = u.followUp();
        if (followUp != null) {
            payload.put("followUp", followUp);
        }
        payload.put("suggestions", extras.suggestions());
        return payload;
    }

    private record Extras(String baselineNote, List<String> suggestions) {}

    private Extras extras(
            ParseOutcome.Understood u,
            QueryResult r,
            QuestionFrame frame,
            SemanticModel model,
            Scope scope,
            boolean needBaseline,
            boolean needSuggestions) {
        boolean fileBound =
                model.datasets().stream().anyMatch(io.staffos.semantic.model.Dataset::questionFile);
        if (needBaseline && needSuggestions && !fileBound) {
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<String> baseFuture =
                        pool.submit(
                                OperationContext.callable(
                                        () -> Baseline.note(queries, u.query(), r, model, scope)));
                List<String> nextSuggestions =
                        suggestions.forAnswer(
                                frame, model, scope, f -> planning.answerable(f, model, scope));
                return new Extras(baseFuture.get(), nextSuggestions);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("回答整理被中断", e);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException re) {
                    throw re;
                }
                throw new IllegalStateException("对比期检查失败", e.getCause());
            }
        }
        String baselineNote =
                needBaseline ? Baseline.note(queries, u.query(), r, model, scope) : "";
        List<String> nextSuggestions =
                needSuggestions
                        ? suggestions.forAnswer(
                                frame, model, scope, f -> planning.answerable(f, model, scope))
                        : List.of();
        return new Extras(baselineNote, nextSuggestions);
    }

    private static QuestionFrame appliedFrame(
            ParseOutcome.Understood parsed,
            QueryService.Answer answer,
            Map<String, Object> payload) {
        var effective = answer.effective();
        var time = effective.time();
        var range = time == null ? null : time.range();
        if (effective.equals(parsed.query()) || range == null) {
            return parsed.frame();
        }
        payload.put("effectiveQuery", effective);
        return parsed.frame().withPeriod(range);
    }

    private static @Nullable QuestionFrame reusable(
            ParseOutcome.Understood parsed,
            QuestionFrame frame,
            boolean table,
            SemanticModel model,
            Scope scope) {
        if (!table) {
            return !parsed.query().detailRows() || frame.extra().detail() != null ? frame : null;
        }
        // 先验证原始单表条件可完整还原，再补入实际采用的区间。
        var restored = TableFollowUp.of(parsed, model, scope);
        var period = frame.asked();
        return restored == null || period == null ? restored : restored.withPeriod(period);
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

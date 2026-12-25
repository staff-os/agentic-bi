package io.staffos.app.intelligence;

import io.staffos.analysis.AnalysisLayout;
import io.staffos.analysis.LayoutCheck;
import io.staffos.analysis.LayoutQueries;
import io.staffos.analysis.SeriesAnalytics;
import io.staffos.analysis.SeriesAnalytics.Analytics;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;

@Service
public class SeriesService {
    private final SemanticRepository semantics;
    private final QueryService queries;
    private final Semaphore permits = new Semaphore(4);

    public SeriesService(SemanticRepository semantics, QueryService queries) {
        this.semantics = semantics;
        this.queries = queries;
    }

    public record SeriesRequest(
            String metric,
            String grain,
            int history,
            int horizon,
            List<AnalysisLayout.LayoutFilter> filters) {}

    public record SeriesResult(
            String metric,
            String grain,
            List<LocalDate> dates,
            List<Double> values,
            List<LocalDate> future,
            Analytics analysis) {}

    public SeriesResult run(SeriesRequest req, Scope scope) {
        String grain = req.grain();
        if (grain == null
                || !List.of("day", "week", "month").contains(grain)
                || req.history() < 8
                || req.history() > 180
                || req.horizon() < 1
                || req.horizon() > 12
                || req.metric() == null
                || req.metric().isBlank()) {
            throw invalid("请选择指标和日、周或月粒度，使用 8–180 个历史周期并预测 1–12 期");
        }
        var model = semantics.current(scope);
        if (model.metric(req.metric())
                .filter(m -> SemanticSearch.queryable(model, m, scope))
                .isEmpty()) {
            throw new BiException(ErrorCode.NOT_FOUND, "指标不存在或不可用");
        }
        if (!permits.tryAcquire()) {
            throw new BiException(ErrorCode.RATE_LIMITED, "时序分析繁忙，请稍后重试");
        }
        try {
            return compute(req, scope, grain, model);
        } finally {
            permits.release();
        }
    }

    private SeriesResult compute(
            SeriesRequest req,
            Scope scope,
            String grain,
            io.staffos.semantic.model.SemanticModel model) {
        var time =
                new AnalysisLayout.LayoutTime(
                        grain, TimeRange.relative("last_n_" + grain + "s", req.history()), null);
        var layout =
                new AnalysisLayout(
                        null,
                        List.of(req.metric()),
                        List.of(),
                        null,
                        time,
                        req.filters(),
                        List.of(),
                        null,
                        500,
                        false,
                        "line",
                        List.of());
        LayoutCheck.validate(layout, model, scope);
        var result = queries.analysisPage(LayoutQueries.toQuery(layout), scope);
        List<LocalDate> dates = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        for (var row : result.rows()) {
            LocalDate date = LocalDate.parse(String.valueOf(row.get("period")).substring(0, 10));
            if (!dates.isEmpty() && !date.equals(next(dates.getLast(), grain, 1))) {
                throw invalid("历史序列缺期，请调整范围或补齐数据");
            }
            if (!(row.get(req.metric()) instanceof Number n)
                    || !Double.isFinite(n.doubleValue())
                    || Math.abs(n.doubleValue()) > 1e30) {
                throw invalid("序列存在缺失或无效数值");
            }
            dates.add(date);
            values.add(n.doubleValue());
        }
        if (values.size() != req.history()) {
            throw invalid("需要 " + req.history() + " 个完整周期，当前仅有 " + values.size() + " 个，请缩小历史范围");
        }
        List<LocalDate> future = new ArrayList<>();
        for (int i = 1; i <= req.horizon(); i++) {
            future.add(next(dates.getLast(), grain, i));
        }
        int season =
                switch (grain) {
                    case "day" -> 7;
                    case "week" -> 52;
                    default -> 12;
                };
        return new SeriesResult(
                req.metric(),
                grain,
                dates,
                values,
                future,
                SeriesAnalytics.analyze(values, req.horizon(), season));
    }

    private static LocalDate next(LocalDate start, String grain, int count) {
        return switch (grain) {
            case "day" -> start.plusDays(count);
            case "week" -> start.plusWeeks(count);
            default -> start.plusMonths(count);
        };
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }
}

package io.staffos.app.intelligence;

import io.staffos.app.intelligence.GoalPlans.BoundGoal;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.freshness.FreshnessService;
import io.staffos.goal.GoalProgress.Control;
import io.staffos.goal.GoalProgress.Facts;
import io.staffos.goal.GoalProgress.Freshness;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.DataFreshness;
import io.staffos.query.result.FullRows;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.service.SemanticRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** 只读已授权的实绩，目标行和交易行不直接关联。 */
@Component
final class GoalActuals {
    private final QueryService queries;
    private final SemanticRepository semantics;
    private final GoalCatalog catalog;
    private final FreshnessService freshness;

    GoalActuals(
            QueryService queries,
            SemanticRepository semantics,
            GoalCatalog catalog,
            FreshnessService freshness) {
        this.queries = queries;
        this.semantics = semantics;
        this.catalog = catalog;
        this.freshness = freshness;
    }

    record Read(
            Facts facts,
            String source,
            String version,
            String permissions,
            List<String> datasets,
            SemanticQuery query) {}

    Read read(BoundGoal goal, LocalDate day, Scope scope) {
        var plan = goal.value();
        var model = semantics.current(scope);
        var binding = catalog.require(scope, plan.metricKey(), plan.orgDimension());
        if (!binding.digest().equals(goal.bindingDigest())
                || !binding.caliber().equals(plan.caliberId())) {
            throw changed();
        }
        var members = goal.members();
        if (members.isEmpty() || !binding.allowed().containsAll(members)) {
            throw GoalCatalog.hidden();
        }
        var q = query(goal, day, binding.dataset());
        var result = queries.allRows(q, model, scope, true).result();
        var lineage = result.lineage();
        if (lineage.unverified() || !lineage.calibers().equals(List.of(plan.caliberId()))) {
            throw changed();
        }
        var source = model.dataset(binding.dataset()).orElseThrow(GoalCatalog::hidden).dataSource();
        return new Read(
                amount(
                        new FullRows(
                                result.withFreshness(
                                        freshness.of(scope.tenant(), lineage.datasets()))),
                        members),
                source,
                lineage.dataAsOf(),
                lineage.aclFingerprint(),
                lineage.datasets(),
                q);
    }

    boolean current(Read read, Scope scope) {
        return read.permissions().equals(queries.accessFingerprint(scope))
                && read.version().equals(queries.currentDataVersion(read.source()))
                && (read.facts().freshness() == Freshness.LATE)
                        == freshness.of(scope.tenant(), read.datasets()).stream()
                                .anyMatch(DataFreshness::late)
                && Objects.equals(read.facts().quality(), queries.qualityFor(read.query(), scope));
    }

    static BiException changed() {
        return new BiException(ErrorCode.CONFLICT, "目标、数据或授权已变化，请重新查询");
    }

    private static SemanticQuery query(BoundGoal goal, LocalDate day, String dataset) {
        var p = goal.value();
        var time =
                new TimeSpec(
                        null,
                        null,
                        TimeSpec.TimeRange.absolute(YearMonth.parse(p.month()).atDay(1), day),
                        List.of(),
                        null,
                        null);
        return new SemanticQuery(
                SemanticQuery.VERSION,
                dataset,
                List.of(new SemanticQuery.MetricRef(p.metricKey(), p.caliberId(), null)),
                List.of(),
                List.of(SemanticQuery.DimensionRef.of(p.orgDimension())),
                FilterNode.leaf(p.orgDimension(), "in", goal.members()),
                null,
                time,
                List.of(),
                null,
                new SemanticQuery.Options("none", null, "bypass", null));
    }

    static Facts amount(FullRows full, List<String> members) {
        var result = full.result();
        if (full.truncated() || result.cached()) {
            return incomplete(result);
        }
        var missing = new HashSet<>(members);
        var keys = result.columns().stream().filter(c -> "dimension".equals(c.role())).toList();
        var cols = result.columns().stream().filter(c -> "metric".equals(c.role())).toList();
        if (missing.size() != members.size() || keys.size() != 1 || cols.size() != 1) {
            return incomplete(result);
        }
        BigDecimal total = BigDecimal.ZERO;
        boolean noValue = false;
        for (var row : result.rows()) {
            Object raw = row.get(cols.getFirst().name());
            Object code = row.get(keys.getFirst().name());
            if (!(code instanceof String name) || !missing.remove(name)) {
                return incomplete(result);
            }
            if (raw == null) {
                noValue = true;
                continue;
            }
            if (!(raw instanceof Number) || raw instanceof Double || raw instanceof Float) {
                return incomplete(result);
            }
            total = total.add(new BigDecimal(raw.toString()));
        }
        if (result.rows().isEmpty() || noValue && members.size() == 1) {
            return new Facts(null, true, freshness(result), result.quality(), Control.NOT_REQUIRED);
        }
        if (noValue || !missing.isEmpty()) {
            return incomplete(result);
        }
        return new Facts(total, true, freshness(result), result.quality(), Control.NOT_REQUIRED);
    }

    private static Facts incomplete(QueryResult r) {
        return new Facts(null, false, freshness(r), r.quality(), Control.NOT_REQUIRED);
    }

    private static Freshness freshness(QueryResult r) {
        // 最大业务日期不能证明整个计划区间完整。未接入权威水位前不放行自动评价。
        return r.freshness().stream().anyMatch(DataFreshness::late)
                ? Freshness.LATE
                : Freshness.UNKNOWN;
    }
}

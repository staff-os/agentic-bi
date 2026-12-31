package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.KeyMetadata;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 全量关联复核只能使用当前租户保存的定义和依据，不从请求接受表、列、SQL 或核验结论。 */
final class RelationReview {
    private RelationReview() {}

    static void authorize(Scope scope) {
        if (!scope.isAdmin() || scope.clearance() < 3) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "全量关联复核需要完整权限的租户管理员确认");
        }
    }

    static RelationAudit inspect(
            DataSourceService sources,
            Scope scope,
            DataSourceRecord source,
            DatasetSpec draft,
            TableMeta base,
            KeyMetadata keys,
            SemanticModel model,
            boolean published,
            JoinSpec join) {
        authorize(scope);
        var measures = totals(draft, base, model, published, scope);
        var checked =
                sources.auditJoin(
                        scope.tenant(),
                        source,
                        base.name(),
                        join.table(),
                        join.keys().stream().map(KeyPair::baseColumn).toList(),
                        join.keys().stream().map(KeyPair::lookupColumn).toList(),
                        identity(base, keys, draft),
                        List.copyOf(measures.values()));
        return checked.map(a ->
                        RelationAudit.summarize(join.alias(), a, List.copyOf(measures.keySet())))
                .orElseGet(() -> RelationAudit.unknown(join.alias(), "全量关联复核未完成，请核对来源后重试"));
    }

    private static List<String> identity(TableMeta base, KeyMetadata keys, DatasetSpec draft) {
        if (!RelationStamp.complete(base, keys.primary()) || keys.primary().size() > 16) {
            return List.of();
        }
        // 非敏感主键默认在编辑器隐藏。仅做库内分组计数，不公开列名、键值或额外投影。
        var bound = GrainEvidence.bind(draft, keys.primary());
        if (bound.isEmpty()
                || bound.stream().anyMatch(k -> !available(draft.field(k).orElseThrow(), base))) {
            return List.of();
        }
        return keys.primary();
    }

    private static boolean available(FieldSpec field, TableMeta base) {
        return !field.calculated()
                && !field.suspectedSensitive()
                && field.sensitivity() < 2
                && base.columns().stream()
                        .anyMatch(c ->
                                c.name().equalsIgnoreCase(field.column())
                                        && !ModelConcepts.sensitive(c)
                                        && c.dataType().equalsIgnoreCase(field.dataType()));
    }

    /** 只有无条件、直接、可加的求和才与物理全表合计等价。已发布指标额外复核当前默认口径。 */
    private static Map<String, String> totals(
            DatasetSpec draft,
            TableMeta base,
            SemanticModel model,
            boolean published,
            Scope scope) {
        Map<String, String> result = new LinkedHashMap<>();
        for (var metric : draft.metrics()) {
            var agg = metric.aggregation();
            if (agg == null
                    || agg.function() != AggFunction.SUM
                    || metric.ratio()
                    || !metric.filters().isEmpty()
                    || metric.additivity() != Additivity.ADDITIVE
                    || published && !current(model, scope, draft, metric, agg.field())) {
                continue;
            }
            var field = draft.field(agg.field()).orElse(null);
            if (field != null
                    && !field.hidden()
                    && field.role() == SemanticType.MEASURE
                    && field.alias().equals(draft.base().alias())
                    && available(field, base)) {
                result.put(metric.key(), field.column());
            }
        }
        return result;
    }

    private static boolean current(
            SemanticModel model, Scope scope, DatasetSpec draft, MetricSpec metric, String field) {
        var m = model.metric(metric.key()).orElse(null);
        if (m == null || m.defaultCaliber() == null || !SemanticSearch.queryable(model, m, scope)) {
            return false;
        }
        var c = model.caliber(m.defaultCaliber()).orElse(null);
        if (c == null) {
            return false;
        }
        var aggregation = c.aggregation();
        return c.status() == CaliberStatus.ACTIVE
                && draft.key().equals(c.dataset())
                && c.filters().isEmpty()
                && c.additivity() == Additivity.ADDITIVE
                && aggregation != null
                && aggregation.fn() == AggFunction.SUM
                && aggregation.field().equals(field);
    }
}

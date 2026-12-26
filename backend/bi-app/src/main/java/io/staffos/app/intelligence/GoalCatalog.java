package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.goal.GoalImport;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.acl.RowFilter;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Component;

/** 首期组织只使用已发布的有限编码目录，拒绝额外的业务行限制。 */
@Component
final class GoalCatalog {
    private final SemanticRepository semantics;
    private final PermissionEngine permissions;

    GoalCatalog(SemanticRepository semantics, PermissionEngine permissions) {
        this.semantics = semantics;
        this.permissions = permissions;
    }

    record Binding(
            String metric,
            String caliber,
            String dataset,
            String dimension,
            String digest,
            String orgRev,
            Set<String> members,
            Set<String> allowed) {
        void requireFull() {
            if (!allowed.containsAll(members)) {
                throw hidden();
            }
        }
    }

    Binding require(Scope scope, String metricKey, String orgDimension) {
        var model = semantics.current(scope);
        var metric =
                model.metric(metricKey)
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .orElseThrow(GoalCatalog::hidden);
        var c =
                model.caliber(java.util.Objects.requireNonNull(metric.defaultCaliber()))
                        .orElseThrow(GoalCatalog::hidden);
        requireAmount(metric, c);
        var ds = model.dataset(c.dataset()).orElseThrow(GoalCatalog::hidden);
        var dim =
                model.dimension(orgDimension)
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .orElseThrow(GoalCatalog::hidden);
        var field = ds.fieldForDimension(dim.key()).orElseThrow(GoalCatalog::hidden);
        permissions.requireField(ds, field, scope);
        if (field.calculated()
                || ds.customSql()
                || ds.family() != null
                || dim.values().isEmpty()
                || dim.values().size() > GoalImport.ROW_LIMIT) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "组织维度须有完整的已发布编码目录和直接绑定");
        }
        Set<String> members = new TreeSet<>();
        for (var item : dim.values()) {
            if (!GoalImport.validCode(item.value()) || !members.add(item.value())) {
                throw hidden();
            }
        }
        var allowed = new TreeSet<>(members);
        for (var row : permissions.rowFilters(model, ds, scope)) {
            if (!(row instanceof RowFilter.In in)
                    || in.exclude()
                    || !in.field().key().equals(field.key())) {
                throw hidden();
            }
            allowed.retainAll(in.values());
        }
        if (allowed.isEmpty()) {
            throw hidden();
        }
        String org = Hashing.sha256(dim.key() + "|" + members);
        String digest =
                Hashing.sha256(
                        metric.key()
                                + "|"
                                + metric.unit()
                                + "|"
                                + c.id()
                                + "|"
                                + c.contentSignature()
                                + "|"
                                + org
                                + "|"
                                + ds);
        return new Binding(
                metric.key(),
                c.id(),
                ds.key(),
                dim.key(),
                digest,
                org,
                Set.copyOf(members),
                Set.copyOf(allowed));
    }

    private static void requireAmount(Metric metric, MetricCaliber c) {
        var agg = c.aggregation();
        if (agg == null
                || agg.fn() != AggFunction.SUM
                || c.status() != CaliberStatus.ACTIVE
                || c.additivity() != Additivity.ADDITIVE
                || metric.polarity() != Polarity.HIGHER_BETTER
                || !("元".equals(metric.unit()) || "CNY".equals(metric.unit()))
                || c.isRatio()
                || c.isComposite()
                || c.timeField() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择正向、人民币、可按月求和的已发布原子指标");
        }
    }

    static BiException hidden() {
        return new BiException(ErrorCode.NOT_FOUND, "目标不存在或不可用");
    }
}

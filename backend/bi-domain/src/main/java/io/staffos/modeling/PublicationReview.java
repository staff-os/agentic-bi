package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.ModelingService.Validation;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.service.SemanticModelException;
import io.staffos.semantic.service.SemanticModelValidator;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 显式校验和实际发布复用同一组校验规则。每次发布都重新从数据源取得证据。 */
record PublicationReview(
        DatasetStore store,
        DataSourceService dataSources,
        SemanticRepository semantics,
        QueryService queries,
        PermissionEngine permissions,
        Clock clock) {

    JoinCheck checkJoin(String tenant, DatasetSpec draft, DataSourceRecord source, JoinSpec join) {
        if (join.keys().isEmpty()) {
            throw ModelingService.invalid("keys", "请至少设置一对关联键");
        }
        if (join.evidence() != null) {
            if (draft.base().customSql()) {
                throw ModelingService.invalid("base", "自定义 SQL 不能复用自动关联");
            }
            return new AutoModeler(
                            tenant, draft, dataSources, source, semantics.forTenant(tenant), store)
                    .verify(join);
        }
        return SqlDatasets.checkJoin(dataSources, tenant, source, draft, join);
    }

    List<RelationAudit> audits(DatasetRecord r, DatasetSpec draft, Scope scope, boolean published) {
        RelationReview.authorize(scope);
        String tenant = scope.tenant();
        var model = semantics.current(scope);
        permissions.requireDomain(model, draft.domain(), scope, "数据集");
        if (!r.tenant().equals(tenant)
                || !r.key().equals(draft.key())
                || published && model.dataset(r.key()).isEmpty()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "请在所属租户下复核当前定义");
        }
        var joins = draft.joins().stream().filter(j -> j.evidence() != null).toList();
        if (joins.isEmpty()) {
            return List.of();
        }
        var source = dataSources.get(tenant, draft.dataSource());
        var lastSync = source.lastSync();
        if (draft.base().customSql()
                || !draft.segments().isEmpty()
                || lastSync == null
                || lastSync.truncated()) {
            return joins.stream()
                    .map(j -> RelationAudit.unknown(j.alias(), "需要完整同步、未分段的物理主表"))
                    .toList();
        }
        String epoch = queries.currentDataVersion(source.key());
        String access = queries.accessFingerprint(scope);
        var automatic = new AutoModeler(tenant, draft, dataSources, source, model, store);
        var results = joins.stream().map(j -> automatic.audit(j, scope, published)).toList();
        if (store.find(r.key())
                        .filter(current ->
                                current.tenant().equals(tenant) && current.version() == r.version())
                        .isEmpty()
                || !source.equals(dataSources.get(tenant, source.key()))
                || model.version() != semantics.current(scope).version()
                || !epoch.equals(queries.currentDataVersion(source.key()))
                || !access.equals(queries.accessFingerprint(scope))) {
            throw new BiException(ErrorCode.CONFLICT, "数据、权限或版本已变化，请重新复核关联");
        }
        return results;
    }

    record Reviewed(DatasetSpec draft, Validation validation) {}

    Reviewed review(
            DatasetRecord r, String tenant, @Nullable DatasetSpec unsaved, @Nullable Scope full) {
        String key = r.key();
        DatasetSpec original = unsaved == null ? r.draft() : unsaved;
        SqlDatasets.checkSourceCompatible(r.draft(), original);
        DataSourceRecord source = dataSources.get(tenant, original.dataSource());
        DataSourceType type = SqlDatasets.modelable(source);
        List<TableMeta> tables = dataSources.tables(tenant, source.key());
        List<Issue> issues = new ArrayList<>();
        DatasetSpec draft =
                SharedDimensions.align(
                        store, r, original, semantics.forTenant(tenant), source, tables, issues);
        TableMeta sqlBase =
                SqlDatasets.inspectForValidation(dataSources, tenant, source, draft, issues);
        issues.addAll(
                SpecValidator.validate(
                        draft, r.published(), semantics.forTenant(tenant), type, tables, sqlBase));
        MeasureChecks.validate(dataSources, source, draft, r.published(), tables, issues);
        if (store.fromPlan(key)
                && issues.stream().noneMatch(Issue::blocking)
                && !PlanRowPolicies.covered(semantics.forTenant(tenant), draft)) {
            issues.add(Issue.error("dataset", PlanRowPolicies.NOTICE));
        }
        FileGrain.validate(source, draft, r.published(), issues);
        Map<String, JoinCheck> checks = new LinkedHashMap<>();
        boolean structural =
                issues.stream().anyMatch(i -> i.blocking() && i.target().startsWith("join:"));
        var results = new LinkedHashMap<String, RelationAudit>();
        if (!structural && (full == null || issues.stream().noneMatch(Issue::blocking))) {
            if (full != null) {
                for (var audit : audits(r, draft, full, false)) {
                    results.put(audit.alias(), audit);
                }
            }
            for (JoinSpec j : draft.joins()) {
                var audit = results.get(j.alias());
                JoinCheck c = audit == null ? checkJoin(tenant, draft, source, j) : audit.check();
                checks.put(j.alias(), c);
                PublishChecks.joinIssues(j, c, issues);
                if (audit == null) {
                    SegmentChecks.joins(dataSources, tenant, source, draft, j, issues);
                }
            }
        }
        if (issues.stream().noneMatch(Issue::blocking)) {
            try {
                new SemanticModelValidator()
                        .validate(
                                SpecCompiler.candidate(
                                        semantics.forTenant(tenant),
                                        draft,
                                        r.published(),
                                        type,
                                        tables,
                                        r.tenant(),
                                        "validator",
                                        clock));
            } catch (SemanticModelException e) {
                e.problems().forEach(p -> issues.add(Issue.error("dataset", "语义层校验：" + p)));
            }
        }
        return new Reviewed(
                draft,
                new Validation(
                        issues,
                        checks,
                        Changes.between(r.published(), draft),
                        PublishChecks.questions(draft),
                        List.copyOf(results.values())));
    }
}

package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.QueryRows;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.acl.RowFilter;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.reconcile.Reconciliation;
import io.staffos.reconcile.Reconciliation.Entry;
import io.staffos.reconcile.Reconciliation.Incomplete;
import io.staffos.reconcile.Reconciliation.ReconcileDefinition;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** 取数统一走语义编译器。控制数读取原始行，不能把重复键先聚合再核验。 */
@Component
public class ReconciliationQueries {
    public record ReconcileSourceMetric(
            String key,
            String name,
            String dataset,
            String datasetName,
            String unit,
            List<String> groups,
            String kind,
            long revision) {}

    public record Binding(String batch, String partition, String access) {}

    private record Side(Dataset dataset, MetricCaliber caliber, FrozenSources.Batch batch) {}

    private final QueryService queries;
    private final PermissionEngine permissions;
    private final SemanticRepository semantics;
    private final FrozenSources frozen;

    public ReconciliationQueries(
            QueryService queries,
            PermissionEngine permissions,
            SemanticRepository semantics,
            FrozenSources frozen) {
        this.queries = queries;
        this.permissions = permissions;
        this.semantics = semantics;
        this.frozen = frozen;
    }

    public List<ReconcileSourceMetric> choices(Scope scope) {
        var model = semantics.current(scope);
        List<ReconcileSourceMetric> results = new ArrayList<>();
        for (var metric : model.metrics()) {
            if (!SemanticSearch.queryable(model, metric, scope)) {
                continue;
            }
            try {
                var side = side(scope, model, metric.key());
                var ds = side.dataset();
                var groups =
                        ds.fields().stream()
                                .filter(f ->
                                        f.dimension() != null
                                                && f.sensitivity() <= scope.clearance())
                                .map(Dataset.DatasetField::dimension)
                                .distinct()
                                .filter(k ->
                                        model.dimension(k)
                                                .filter(d ->
                                                        SemanticSearch.visible(
                                                                model, d.domain(), scope))
                                                .isPresent())
                                .toList();
                results.add(
                        new ReconcileSourceMetric(
                                metric.key(),
                                metric.name(),
                                ds.key(),
                                ds.name(),
                                metric.unit(),
                                groups,
                                side.batch().kind(),
                                side.batch().revision()));
            } catch (Incomplete ignored) {
                // 目录只列出可以固定版本的可加指标。
            }
        }
        return List.copyOf(results);
    }

    private Side side(Scope scope, SemanticModel model, String key) {
        Metric metric =
                model.metric(key)
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .orElseThrow(ReconciliationQueries::denied);
        var c =
                model.caliber(java.util.Objects.requireNonNull(metric.defaultCaliber()))
                        .orElseThrow(ReconciliationQueries::denied);
        var aggregation = c.aggregation();
        if (c.status() != CaliberStatus.ACTIVE
                || aggregation == null
                || aggregation.fn() != AggFunction.SUM
                || c.additivity() != Additivity.ADDITIVE
                || c.isRatio()
                || c.isComposite()
                || c.timeField() == null) {
            throw new Incomplete("UNSUPPORTED_METRIC");
        }
        Dataset ds = model.dataset(c.dataset()).orElseThrow(ReconciliationQueries::denied);
        if (ds.customSql() || ds.family() != null) {
            throw new Incomplete("SOURCE_NOT_FROZEN");
        }
        return new Side(ds, c, frozen.require(scope, ds));
    }

    public Binding bind(ReconcileDefinition d, Scope scope) {
        return bind(d, scope, semantics.current(scope));
    }

    public Binding bind(ReconcileDefinition d, Scope scope, SemanticModel model) {
        d.validate();
        Side a = side(scope, model, d.metric());
        Side b = side(scope, model, d.controlMetric());
        if (!b.dataset().key().equals(d.controlDataset())
                || a.dataset().dataSource().equals(b.dataset().dataSource())
                || !"FILE".equals(b.batch().kind())
                || !b.caliber().filters().isEmpty()
                || !b.dataset().joins().isEmpty()) {
            throw new Incomplete("CONTROL_NOT_INDEPENDENT");
        }
        if (!model.metric(d.metric()).orElseThrow().unit().equals(d.unit())
                || !model.metric(d.controlMetric()).orElseThrow().unit().equals(d.unit())) {
            throw new Incomplete("UNIT_MISMATCH");
        }
        String partition = partition(scope, model, a.dataset(), d);
        if (!partition.equals(partition(scope, model, b.dataset(), d))) {
            throw new Incomplete("SCOPE_UNPROVEN");
        }
        verifyQuery(scope, model, query(d, true, d.controlKey()));
        verifyQuery(scope, model, query(d, false, d.groupKey()));
        String batch = Hashing.sha256(a.toString() + "|" + b + "|" + d.period() + "|" + d.batch());
        return new Binding(batch, Hashing.sha256(partition), queries.accessFingerprint(scope));
    }

    private String partition(
            Scope scope, SemanticModel model, Dataset dataset, ReconcileDefinition d) {
        var rows = permissions.rowFilters(model, dataset, scope);
        if (rows.isEmpty() && d.scopeRef() == Reconciliation.Partition.ALL) {
            return "ALL";
        }
        if (d.scopeRef() == Reconciliation.Partition.PARTITION
                && rows.size() == 1
                && rows.getFirst() instanceof RowFilter.In in
                && !in.exclude()
                && in.field().dimension() != null
                && in.values().size() == 1
                && !in.values().getFirst().isBlank()) {
            return "ONE:" + in.field().dimension() + ":" + in.values().getFirst();
        }
        throw new Incomplete("SCOPE_UNPROVEN");
    }

    private void verifyQuery(Scope scope, SemanticModel model, SemanticQuery q) {
        var compiled = queries.compile(q, model, scope);
        if (!compiled.masks().isEmpty()
                || compiled.labels().values().stream().anyMatch(map -> !map.isEmpty())) {
            throw new Incomplete("UNSAFE_KEY");
        }
        if (!q.dimensions().isEmpty()) {
            var ds = model.dataset(compiled.datasets().getFirst()).orElseThrow();
            var field =
                    ds.fieldForDimension(q.dimensions().getFirst().dimension())
                            .orElseThrow(ReconciliationQueries::denied);
            permissions.requireField(ds, field, scope);
            if (field.calculated()
                    || !field.dataType()
                            .toLowerCase(java.util.Locale.ROOT)
                            .matches(".*(char|string|text).*")) {
                throw new Incomplete("UNSAFE_KEY");
            }
        }
    }

    private static SemanticQuery query(
            ReconcileDefinition d, boolean control, @Nullable String group) {
        var month = d.period();
        var time =
                new TimeSpec(
                        null,
                        null,
                        TimeSpec.TimeRange.absolute(month.atDay(1), month.atEndOfMonth()),
                        List.of(),
                        null,
                        null);
        return new SemanticQuery(
                SemanticQuery.VERSION,
                control ? d.controlDataset() : null,
                List.of(MetricRef.of(control ? d.controlMetric() : d.metric())),
                List.of(),
                group == null ? List.of() : List.of(DimensionRef.of(group)),
                null,
                null,
                time,
                List.of(),
                null,
                new SemanticQuery.Options(control ? "detail" : "none", null, "bypass", null));
    }

    public Reconciliation.Comparison compare(
            ReconcileDefinition d, Scope scope, Binding expected, Runnable checkpoint) {
        return compare(d, scope, expected, semantics.current(scope), checkpoint);
    }

    public Reconciliation.Comparison compare(
            ReconcileDefinition d,
            Scope scope,
            Binding expected,
            SemanticModel model,
            Runnable checkpoint) {
        if (!expected.equals(bind(d, scope, model))) {
            throw new Incomplete("VERSION_MOVED");
        }
        var control = read(query(d, true, d.controlKey()), model, scope);
        checkpoint.run();
        var actual = new ArrayList<Entry>();
        if (d.grouped()) {
            actual.addAll(read(query(d, false, d.groupKey()), model, scope));
            if (actual.stream().anyMatch(e -> Reconciliation.TOTAL.equals(e.code()))) {
                throw new Incomplete("RESERVED_KEY");
            }
            checkpoint.run();
        }
        actual.addAll(read(query(d, false, null), model, scope));
        checkpoint.run();
        if (!expected.equals(bind(d, scope, model))) {
            throw new Incomplete("VERSION_MOVED");
        }
        return Reconciliation.compare(d, actual, control);
    }

    private List<Entry> read(SemanticQuery query, SemanticModel model, Scope scope) {
        QueryRows page = queries.allRows(query, model, scope, true);
        if (!page.complete()) {
            throw new Incomplete("TRUNCATED");
        }
        if (page.rows().isEmpty()) {
            throw new Incomplete("MISSING_ROWS");
        }
        QueryResult r = page.result();
        var checkStatus = r.quality();
        if (checkStatus != null && checkStatus.held()) {
            throw new Incomplete("QUALITY_HOLD");
        }
        String name =
                r.columns().stream()
                        .filter(c -> "metric".equals(c.role()))
                        .findFirst()
                        .orElseThrow()
                        .name();
        String group =
                r.columns().stream()
                        .filter(c -> "dimension".equals(c.role()))
                        .map(c -> c.name())
                        .findFirst()
                        .orElse(null);
        if (query.dimensions().isEmpty() != (group == null)) {
            throw new Incomplete("MISSING_KEY");
        }
        List<Entry> result = new ArrayList<>();
        for (Map<String, Object> row : page.rows()) {
            Object value = row.get(name);
            if (value instanceof Double || value instanceof Float) {
                throw new Incomplete("INEXACT_AMOUNT");
            }
            if (value != null && !(value instanceof Number)) {
                throw new Incomplete("INVALID_AMOUNT");
            }
            Object code = group == null ? Reconciliation.TOTAL : row.get(group);
            if (!(code instanceof String k)) {
                throw new Incomplete("INVALID_KEY");
            }
            result.add(new Entry(k, value == null ? null : new BigDecimal(value.toString())));
        }
        return result;
    }

    private static BiException denied() {
        return new BiException(ErrorCode.PERMISSION_DENIED, "无法核实两侧的取数范围");
    }
}

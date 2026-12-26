package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.OntologyPaths.hidden;
import static io.staffos.app.intelligence.OntologyPaths.invalid;

import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** 将明确选定的对象和关系编为一条受权 SemQ。不能表达的条件必须拒绝，不能静默略去。 */
@Component
public class BusinessQuery {
    public record Measure(Ref asset, String metric) {}

    public record Selection(
            String session,
            List<String> datasets,
            List<Measure> measures,
            @Nullable String groupKey,
            @Nullable String filterKey,
            @Nullable String option,
            @Nullable Ref relation,
            @Nullable String asOf,
            LocalDate start,
            LocalDate end) {
        public Selection {
            datasets = io.staffos.common.Copies.list(datasets);
            measures = io.staffos.common.Copies.list(measures);
        }
    }

    public record Plan(
            SemanticModel view,
            SemanticQuery query,
            List<Ref> references,
            List<String> descriptions,
            String title,
            String access) {}

    private final OntologyPaths paths;
    private final PermissionEngine permissions;
    private final QueryService queries;

    public BusinessQuery(OntologyPaths paths, PermissionEngine permissions, QueryService queries) {
        this.paths = paths;
        this.permissions = permissions;
        this.queries = queries;
    }

    public static void requireSelection(Selection selection) {
        if (selection.session() == null
                || selection.session().isBlank()
                || selection.datasets().size() > 3
                || selection.measures().isEmpty()
                || selection.measures().size() > 5
                || selection.start() == null
                || selection.end() == null
                || selection.start().isAfter(selection.end())
                || selection.start().plusYears(10).isBefore(selection.end())) {
            throw invalid("MISSING_CONDITIONS", "请选择会话、一至五个指标和不超过十年的完整日期范围");
        }
        if (selection.relation() == null && selection.asOf() != null) {
            throw invalid("TIME_ROLE_REQUIRED", "请先指定按观察时点归属的关系");
        }
    }

    private static Metric metric(
            SemanticModel model, Scope scope, OntologyAsset asset, String key) {
        if (key == null || asset.dataset() == null || !asset.metricRefs().contains(key)) {
            throw hidden();
        }
        var metric =
                model.metric(key)
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .orElseThrow(OntologyPaths::hidden);
        if (!model.datasetsOf(key).equals(List.of(asset.dataset()))) {
            throw hidden();
        }
        return metric;
    }

    public Plan plan(SemanticModel model, Scope scope, Selection request, @Nullable String value) {
        requireSelection(request);
        var objects = new ArrayList<OntologyAsset>();
        var metrics = new ArrayList<MetricRef>();
        var roles = new ArrayList<String>();
        var labels = new ArrayList<String>();
        var refs = new LinkedHashSet<Ref>();
        for (var selected : request.measures()) {
            var asset = OntologyPaths.resolve(model, scope, selected.asset(), request.datasets());
            Metric m = metric(model, scope, asset, selected.metric());
            var ref = new MetricRef(m.key(), m.defaultCaliber(), null);
            if (metrics.contains(ref)) {
                throw invalid("AMBIGUOUS_OBJECT", "同一指标出现多次，请选择一个来源");
            }
            var c = model.caliber(m.defaultCaliber()).orElseThrow(OntologyPaths::hidden);
            if (asset.occurredAt() != null && !Objects.equals(asset.occurredAt(), c.timeField())) {
                throw invalid("TIME_ROLE_REQUIRED", "事件时间与指标口径不一致");
            }
            metrics.add(ref);
            objects.add(asset);
            refs.add(selected.asset());
            String role =
                    asset.profile() == null
                            ? c.timeField()
                            : Objects.requireNonNull(asset.profile()).timeRole();
            roles.add(asset.label() + " · " + m.name() + " · " + role + " · " + m.defaultCaliber());
            labels.add(m.name());
        }
        var first = objects.getFirst();
        var profile = first.profile();
        if (objects.stream().map(OntologyAsset::id).distinct().count() > 1) {
            commonGrain(scope, model, objects, request);
        }
        String group = request.groupKey();
        SemanticModel view = model;
        if (request.relation() == null) {
            if (group != null) {
                requireGroup(model, scope, objects, group);
            }
        } else {
            var link = OntologyPaths.resolve(model, scope, request.relation(), request.datasets());
            var relation = link.relation();
            if (relation == null
                    || !relation.source().equals(OntologyPaths.ref(first))
                    || objects.stream().anyMatch(a -> !first.id().equals(a.id()))
                    || group == null) {
                throw hidden();
            }
            var r = paths.bind(model, scope, link, request.asOf());
            paths.requireCertified(model, scope, link, request.asOf());
            view = r.apply(model, group, scope, permissions);
            refs.add(request.relation());
            refs.add(relation.target());
            roles.add(
                    link.label()
                            + " · "
                            + switch (relation.timeBinding().mode()) {
                                case AT_EVENT -> "按业务发生时间归属";
                                case AS_OF -> "按 " + request.asOf() + " 的归属";
                                case STATIC -> "按固定关系";
                                case VERSION_KEY -> "按版本键归属";
                            });
        }
        var filter = filter(model, scope, objects, request.filterKey(), value);
        var time =
                new TimeSpec(
                        null,
                        null,
                        TimeSpec.TimeRange.absolute(request.start(), request.end()),
                        List.of(),
                        profile == null ? null : profile.zone(),
                        profile == null ? null : profile.calendar());
        var q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        metrics,
                        List.of(),
                        group == null ? List.of() : List.of(DimensionRef.of(group)),
                        filter,
                        null,
                        time,
                        List.of(),
                        null,
                        new SemanticQuery.Options("none", null, "bypass", null));
        var compiled = queries.compile(q, view, scope);
        if (!compiled.masks().isEmpty()) {
            throw invalid("SCOPE_UNPROVEN", "无法按脱敏编码对齐对象");
        }
        String groupText =
                group == null
                        ? ""
                        : "按"
                                + model.dimension(group).orElseThrow(OntologyPaths::hidden).name()
                                + "分组，";
        if (filter != null) {
            roles.add(model.dimension(filter.field()).orElseThrow().name() + "已限定为所选取值");
        }
        String title =
                request.start()
                        + " 至 "
                        + request.end()
                        + "，"
                        + groupText
                        + String.join("、", labels);
        return new Plan(
                view, q, List.copyOf(refs), List.copyOf(roles), title, compiled.aclFingerprint());
    }

    private static @Nullable FilterNode filter(
            SemanticModel model,
            Scope scope,
            List<OntologyAsset> objects,
            @Nullable String key,
            @Nullable String value) {
        if (key == null && value == null) {
            return null;
        }
        if (key == null || value == null) {
            throw invalid("AMBIGUOUS_OBJECT", "筛选条件不完整，请重新选择已授权的值");
        }
        requireGroup(model, scope, objects, key);
        var dim = model.dimension(key).orElseThrow(OntologyPaths::hidden);
        if (!dim.normalize(value).equals(value)) {
            throw invalid("AMBIGUOUS_OBJECT", "编码与别名冲突，请选择可区分的字段");
        }
        return FilterNode.leaf(key, "eq", value);
    }

    private static void requireGroup(
            SemanticModel model, Scope scope, List<OntologyAsset> objects, String key) {
        if (objects.stream().anyMatch(a -> !OntologyPaths.allowed(model, scope, a, key))) {
            throw hidden();
        }
        if (objects.size() > 1) {
            var dimension = model.dimension(key).orElseThrow(OntologyPaths::hidden);
            var types =
                    objects.stream()
                            .map(a ->
                                    model.dataset(a.dataset())
                                            .orElseThrow()
                                            .fieldForDimension(key)
                                            .orElseThrow()
                                            .dataType())
                            .distinct()
                            .toList();
            if (types.size() != 1 || !dimension.labels().isEmpty()) {
                throw invalid("GRAIN_MISMATCH", "共同维度的类型或编码不一致");
            }
        }
    }

    private void commonGrain(
            Scope scope, SemanticModel model, List<OntologyAsset> objects, Selection request) {
        var first = objects.getFirst();
        var common = first.profile();
        if (common == null || request.relation() != null || request.groupKey() == null) {
            throw invalid("GRAIN_MISMATCH", "跨对象分析请确认共同分组字段、编码体系和时间角色");
        }
        var source = model.dataset(first.dataset()).orElseThrow().dataSource();
        var unit = model.metric(request.measures().getFirst().metric()).orElseThrow().unit();
        for (int i = 0; i < objects.size(); i++) {
            var a = objects.get(i);
            var p = a.profile();
            var ds = model.dataset(a.dataset()).orElseThrow();
            if (p == null
                    || !common.namespace().equals(p.namespace())
                    || !common.zone().equals(p.zone())
                    || !common.calendar().equals(p.calendar())
                    || !Objects.equals(common.currency(), p.currency())
                    || !source.equals(ds.dataSource())
                    || !Objects.equals(
                            unit,
                            model.metric(request.measures().get(i).metric())
                                    .orElseThrow()
                                    .unit())) {
                throw invalid("GRAIN_MISMATCH", "指标来源、日历、单位或编码体系不兼容，请分开查看");
            }
            paths.requireCertified(model, scope, a, null);
        }
    }
}

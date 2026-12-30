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
            LocalDate end,
            List<Ref> relations,
            @Nullable String calculation,
            @Nullable String grain) {
        public Selection {
            datasets = io.staffos.common.Copies.list(datasets);
            measures = io.staffos.common.Copies.list(measures);
            relations = io.staffos.common.Copies.list(relations);
        }

        /** 保留单路径的原调用契约。 */
        public Selection(
                String session,
                List<String> datasets,
                List<Measure> measures,
                @Nullable String groupKey,
                @Nullable String filterKey,
                @Nullable String option,
                @Nullable Ref relation,
                @Nullable String asOf,
                LocalDate... range) {
            this(
                    session,
                    datasets,
                    measures,
                    groupKey,
                    filterKey,
                    option,
                    relation,
                    asOf,
                    range.length == 2 ? range[0] : null,
                    range.length == 2 ? range[1] : null,
                    List.of(),
                    null,
                    null);
        }

        public List<Ref> links() {
            return relation == null ? relations : List.of(relation);
        }

        Selection withoutOption() {
            return withoutOption(filterKey);
        }

        Selection withoutOption(@Nullable String key) {
            return new Selection(
                    session,
                    datasets,
                    measures,
                    groupKey,
                    key,
                    null,
                    relation,
                    asOf,
                    start,
                    end,
                    relations,
                    calculation,
                    grain);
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
    private java.util.function.ToLongFunction<String> settingsRevision = t -> 0;
    private java.util.function.Predicate<String> multiple = t -> false;
    private java.util.function.Predicate<String> temporal = t -> false;

    public void pilots(
            java.util.function.Predicate<String> multiFact,
            java.util.function.Predicate<String> history) {
        multiple = multiFact;
        temporal = history;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void configure(QueryPilots settings) {
        pilots(t -> settings.current(t).multiFact(), t -> settings.current(t).temporal());
        settingsRevision = t -> settings.current(t).revision();
    }

    long revision(String tenant) {
        return settingsRevision.applyAsLong(tenant);
    }

    boolean enabled(String tenant, boolean history) {
        return (history ? temporal : multiple).test(tenant);
    }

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
        if (selection.relation() != null && !selection.relations().isEmpty()
                || selection.relations().size() > 5) {
            throw invalid("AMBIGUOUS_OBJECT", "请为每份事实只指定一条有效关系");
        }
        if (selection.links().isEmpty() && selection.asOf() != null) {
            throw invalid("TIME_ROLE_REQUIRED", "请先指定按观察时点归属的关系");
        }
        if (selection.grain() != null
                && !List.of("day", "week", "month", "quarter", "year")
                        .contains(selection.grain())) {
            throw invalid("GRAIN_MISMATCH", "请明确选择日、周、月、季度或年");
        }
        if (selection.calculation() != null
                && (selection.measures().size() != 2
                        || !List.of("DIFFERENCE", "RATIO").contains(selection.calculation()))) {
            throw invalid("GRAIN_MISMATCH", "差额和比例需要两个明确、有序的指标");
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
        requireEnabled(scope, request);
        var objects = new ArrayList<OntologyAsset>();
        var metrics = new ArrayList<MetricRef>();
        var roles = new ArrayList<String>();
        var labels = new ArrayList<String>();
        var refs = new LinkedHashSet<Ref>();
        for (var selected : request.measures()) {
            var asset = OntologyPaths.resolve(model, scope, selected.asset(), request.datasets());
            permissions.requireDomain(model, asset.domain(), scope, "业务对象");
            Metric m = metric(model, scope, asset, selected.metric());
            var ref = new MetricRef(m.key(), m.defaultCaliber(), null);
            if (metrics.contains(ref)) {
                throw invalid("AMBIGUOUS_OBJECT", "同一指标出现多次，请选择一个来源");
            }
            var c = model.caliber(m.defaultCaliber()).orElseThrow(OntologyPaths::hidden);
            if (asset.occurredAt() != null && !Objects.equals(asset.occurredAt(), c.timeField())
                    || eventPath(model, scope, request, asset)
                            && !Objects.equals(
                                    Objects.requireNonNullElse(
                                            asset.occurredAt(),
                                            model.dataset(asset.dataset())
                                                    .orElseThrow()
                                                    .timeField()),
                                    c.timeField())) {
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
            roles.add("各事实按各自业务时间独立汇总，再按共同范围对齐。缺少的分支不补零。");
        }
        String group = request.groupKey();
        SemanticModel view = model;
        if (request.links().isEmpty()) {
            if (group != null) {
                requireGroup(model, scope, objects, group);
            }
        } else {
            if (group == null) {
                throw invalid("MISSING_CONDITIONS", "请指定按关系归属的分组维度");
            }
            var projection =
                    paths.project(
                            model,
                            scope,
                            objects,
                            request.links(),
                            request.datasets(),
                            group,
                            request.asOf());
            view = projection.view();
            refs.addAll(projection.references());
            roles.addAll(projection.descriptions());
        }
        var filter = filter(model, scope, objects, request.filterKey(), value);
        var time =
                new TimeSpec(
                        null,
                        request.grain(),
                        TimeSpec.TimeRange.absolute(request.start(), request.end()),
                        List.of(),
                        profile == null ? null : profile.zone(),
                        profile == null ? null : profile.calendar());
        var q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        metrics,
                        calculation(request, model, roles),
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
        String grain = request.grain();
        if (grain != null) {
            roles.add(
                    "按"
                            + switch (grain) {
                                case "day" -> "日";
                                case "week" -> "周";
                                case "month" -> "月";
                                case "quarter" -> "季度";
                                default -> "年";
                            }
                            + "分别核算");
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

    void requireEnabled(Scope scope, Selection request) {
        long distinct = request.measures().stream().map(Measure::asset).distinct().count();
        boolean needsMulti =
                distinct > 1 && (request.groupKey() == null || !request.links().isEmpty())
                        || request.calculation() != null
                        || request.grain() != null && (distinct > 1 || request.links().isEmpty());
        if (needsMulti && !multiple.test(scope.tenant())
                || !request.relations().isEmpty() && !temporal.test(scope.tenant())
                || !request.links().isEmpty()
                        && request.grain() != null
                        && !temporal.test(scope.tenant())) {
            throw invalid("PILOT_DISABLED", "该查询扩展尚未启用或已停用，请重新选择");
        }
    }

    private static boolean eventPath(
            SemanticModel model, Scope scope, Selection request, OntologyAsset asset) {
        return request.links().stream()
                .map(r -> OntologyPaths.resolve(model, scope, r, request.datasets()).relation())
                .anyMatch(r ->
                        r != null
                                && r.source().equals(OntologyPaths.ref(asset))
                                && r.timeBinding().mode() == OntologyAsset.Mode.AT_EVENT);
    }

    private static List<SemanticQuery.Derived> calculation(
            Selection request, SemanticModel model, List<String> descriptions) {
        if (request.calculation() == null) {
            return List.of();
        }
        var first = request.measures().getFirst();
        var second = request.measures().getLast();
        var a = model.metric(first.metric()).orElseThrow(OntologyPaths::hidden);
        var b = model.metric(second.metric()).orElseThrow(OntologyPaths::hidden);
        if (model.datasetsOf(a.key()).equals(model.datasetsOf(b.key()))
                || a.unit().isBlank()
                || !a.unit().equals(b.unit())
                || !additive(a, model)
                || !additive(b, model)) {
            throw invalid("GRAIN_MISMATCH", "仅能用两份不同事实中可相加、同单位的已发布总量进行跨事实计算");
        }
        if ("DIFFERENCE".equals(request.calculation())) {
            descriptions.add("差额为 " + a.name() + " 减 " + b.name() + "，单位 " + a.unit());
            return List.of(
                    new SemanticQuery.Derived("calculated_value", a.key() + " - " + b.key()));
        }
        descriptions.add("合计之比为 " + a.name() + " 除以 " + b.name() + "。分母为零或任一侧缺失时留空，不推断转化关系。");
        return List.of(
                new SemanticQuery.Derived(
                        "metric_ratio", "ratio(" + a.key() + ", " + b.key() + ")"));
    }

    private static boolean additive(Metric m, SemanticModel model) {
        var c = model.caliber(m.defaultCaliber()).orElseThrow(OntologyPaths::hidden);
        var agg = c.aggregation();
        return c.status() == io.staffos.semantic.model.Enums.CaliberStatus.ACTIVE
                && c.additivity() == io.staffos.semantic.model.Enums.Additivity.ADDITIVE
                && agg != null
                && (agg.fn() == io.staffos.semantic.model.Enums.AggFunction.SUM
                        || agg.fn() == io.staffos.semantic.model.Enums.AggFunction.COUNT)
                && !"percent".equals(m.format())
                && m.key().matches("[a-zA-Z_][a-zA-Z_0-9]*");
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
        if (common == null || common.namespace().isBlank() || common.timeRole().isBlank()) {
            throw invalid("GRAIN_MISMATCH", "跨对象分析请确认共同分组字段、编码体系和时间角色");
        }
        var source = model.dataset(first.dataset()).orElseThrow().dataSource();
        var unit = model.metric(request.measures().getFirst().metric()).orElseThrow().unit();
        for (int i = 0; i < objects.size(); i++) {
            var a = objects.get(i);
            var p = a.profile();
            var ds = model.dataset(a.dataset()).orElseThrow();
            if (p == null
                    || p.timeRole().isBlank()
                    || !a.domain().equals(first.domain())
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

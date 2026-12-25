package io.staffos.metrics;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.metrics.MetricViews.AtomicDatasetOption;
import io.staffos.metrics.MetricViews.CaliberEditor;
import io.staffos.metrics.MetricViews.CaliberReview;
import io.staffos.metrics.MetricViews.CaliberVersion;
import io.staffos.metrics.MetricViews.EditorField;
import io.staffos.metrics.MetricViews.KeyName;
import io.staffos.metrics.MetricViews.MetricActions;
import io.staffos.metrics.MetricViews.MetricDetail;
import io.staffos.metrics.MetricViews.MetricEntry;
import io.staffos.metrics.MetricViews.MetricLineage;
import io.staffos.metrics.MetricViews.MetricUse;
import io.staffos.query.compile.CaliberTimeline;
import io.staffos.query.compile.CaliberTimeline.CaliberSegment;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TableFamily;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.CaliberText;
import io.staffos.semantic.service.DependentAssetProvider;
import io.staffos.semantic.service.DependentAssetProvider.AssetUse;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** The read side of metric management: catalog, detail, trend and the review queue. */
public final class MetricQueries {
    private final SemanticRepository semantics;
    private final MetricChangeStore store;
    private final List<DependentAssetProvider> assets;
    private final Replayer replayer;

    MetricQueries(
            SemanticRepository semantics,
            MetricChangeStore store,
            List<DependentAssetProvider> assets,
            Replayer replayer) {
        this.semantics = semantics;
        this.store = store;
        this.assets = List.copyOf(assets);
        this.replayer = replayer;
    }

    /** Metrics the user may see; for data stewards also new composite metrics under review. */
    public List<MetricEntry> catalog(Scope scope) {
        SemanticModel m = semantics.current(scope);
        Map<String, CaliberChange> open = new LinkedHashMap<>();
        store.changes().stream()
                .filter(c -> c.open() && known(c, m, scope))
                .forEach(c -> open.put(c.metric(), c));
        List<MetricEntry> out = new ArrayList<>();
        for (Metric x : m.metrics()) {
            if (!inspectable(m, x, scope)) {
                continue;
            }
            MetricCaliber c = current(m, x);
            CaliberChange change = open.get(x.key());
            out.add(
                    new MetricEntry(
                            x.key(),
                            x.name(),
                            x.synonyms(),
                            x.description(),
                            x.domain(),
                            domainName(m, x.domain()),
                            type(x.type()),
                            x.unit(),
                            x.format(),
                            c == null ? null : c.id(),
                            c == null ? "" : CaliberText.describe(c, m),
                            change == null ? null : status(change.status()),
                            false,
                            Boolean.TRUE.equals(x.offline())));
        }
        if (Access.steward(scope)) {
            for (CompositeDefinition d : store.composites()) {
                if (d.active() || m.metric(d.key()).isPresent() || !open.containsKey(d.key())) {
                    continue;
                }
                CaliberChange first = open.get(d.key());
                out.add(
                        new MetricEntry(
                                d.key(),
                                d.name(),
                                d.synonyms(),
                                d.description(),
                                d.domain(),
                                domainName(m, d.domain()),
                                type(d.type()),
                                d.unit(),
                                d.format(),
                                null,
                                first == null ? "" : candidateText(m, d, first),
                                first == null ? null : status(first.status()),
                                true,
                                false));
            }
        }
        return out;
    }

    /** A metric's detail page. */
    public MetricDetail detail(Scope scope, String key) {
        SemanticModel m = semantics.current(scope);
        Metric metric = metric(m, key, scope);
        CaliberChange open =
                store.changes(key).stream()
                        .filter(c -> c.open() && known(c, m, scope))
                        .findFirst()
                        .orElse(null);
        MetricCaliber current = current(m, metric);
        List<CaliberVersion> versions = versions(m, metric, current, open, scope);
        CaliberVersion currentView =
                versions.stream()
                        .filter(v -> "current".equals(v.status()))
                        .findFirst()
                        .orElse(null);
        boolean steward = Access.steward(scope);
        boolean earlier =
                current != null
                        && m.calibersOf(key).stream()
                                .anyMatch(c ->
                                        c.status() == CaliberStatus.ACTIVE
                                                && c.version() < current.version()
                                                && !c.id().equals(current.id()));
        boolean mine = open != null && open.proposedBy().equals(scope.userId());
        boolean review = steward && open != null && open.status() == CaliberChange.Status.REVIEW;
        String note = null;
        if (review && mine) {
            review = false;
            note = "等待其他数据管理员或平台管理员评审";
        } else if (steward
                && open != null
                && !mine
                && open.status() == CaliberChange.Status.DRAFT) {
            note = open.proposedBy() + " 正在修改这个指标的口径";
        }
        boolean edit = steward && (open == null || mine);
        MetricActions actions =
                new MetricActions(edit, review, steward && earlier && open == null, note);
        return new MetricDetail(
                metric.key(),
                metric.name(),
                metric.synonyms(),
                metric.description(),
                domainName(m, metric.domain()),
                type(metric.type()),
                metric.unit(),
                metric.format(),
                metric.owner(),
                Boolean.TRUE.equals(metric.offline()),
                currentView,
                lineage(m, metric, current, open),
                versions,
                uses(m, key, scope),
                m.metrics().stream()
                        .filter(x -> x.dependsOn().contains(key))
                        .filter(x -> SemanticSearch.queryable(m, x, scope))
                        .map(x -> new KeyName(x.key(), x.name()))
                        .toList(),
                m.verifiedQueries(scope.tenant()).stream()
                        .filter(q -> !q.disabled() && q.metrics().contains(key))
                        .map(VerifiedQuery::question)
                        .toList(),
                actions,
                steward ? editor(m, metric, current, open, scope) : null);
    }

    /** The metric's last weeks under its current caliber, with the viewer's permissions. */
    public List<Replay.Compared> trend(Scope scope, String key) {
        SemanticModel m = semantics.current(scope);
        Metric metric = metric(m, key, scope);
        if (Boolean.TRUE.equals(metric.offline()) || current(m, metric) == null) {
            return List.of();
        }
        return replayer.trend(m, key, scope);
    }

    /** Visible datasets and their fields/dimensions for creating an atomic metric. */
    public List<AtomicDatasetOption> atomicOptions(Scope scope) {
        Access.requireSteward(scope);
        SemanticModel m = semantics.current(scope);
        List<AtomicDatasetOption> out = new ArrayList<>();
        for (Dataset ds : m.datasets()) {
            if (!SemanticSearch.visible(m, ds.domain(), scope)) {
                continue;
            }
            List<EditorField> fields = editorFields(m, ds);
            String defaultTime =
                    ds.fields().stream()
                            .filter(f -> f.semanticType() == SemanticType.TIME)
                            .map(Dataset.DatasetField::key)
                            .findFirst()
                            .orElse("");
            List<KeyName> dims = dimensionsOf(m, Set.of(ds.key()), scope);
            out.add(
                    new AtomicDatasetOption(
                            ds.key(),
                            ds.name(),
                            ds.domain(),
                            domainName(m, ds.domain()),
                            ds.dataSource(),
                            ds.baseLabel(),
                            defaultTime,
                            fields,
                            dims));
        }
        return out;
    }

    /** Versions waiting for review, oldest submission first. */
    public List<CaliberReview> reviews(Scope scope) {
        Access.requireSteward(scope);
        SemanticModel m = semantics.current(scope);
        List<CaliberReview> out = new ArrayList<>();
        for (CaliberChange c : store.changes()) {
            if (c.status() != CaliberChange.Status.REVIEW || !known(c, m, scope)) {
                continue;
            }
            Optional<Metric> metric = m.metric(c.metric());
            Optional<CompositeDefinition> fresh = store.composite(c.metric());
            String name =
                    metric.map(Metric::name)
                            .orElse(fresh.map(CompositeDefinition::name).orElse(""));
            MetricCaliber current = metric.map(x -> current(m, x)).orElse(null);
            MetricCaliber proposed =
                    c.definition()
                            .toCaliber(
                                    c.metric(),
                                    c.version(),
                                    c.dataset(),
                                    c.reason(),
                                    CaliberStatus.DRAFT,
                                    null);
            Replay replay = c.replay();
            out.add(
                    new CaliberReview(
                            c.metric(),
                            name,
                            c.caliberId(),
                            c.version(),
                            c.proposedBy(),
                            c.submittedAt(),
                            c.reason(),
                            CaliberText.diff(current, proposed, m),
                            replay == null ? null : replay.maxChange(),
                            metric.isEmpty()));
        }
        out.sort(Comparator.comparing(r -> String.valueOf(r.submittedAt())));
        return out;
    }

    // ---------------------------------------------------------------- parts

    /** A visible metric, or for a data steward a new composite metric under review. */
    Metric metric(SemanticModel m, String key, Scope scope) {
        Optional<Metric> found = m.metric(key).filter(x -> inspectable(m, x, scope));
        if (found.isPresent()) {
            return found.get();
        }
        if (Access.steward(scope)) {
            Optional<CompositeDefinition> d = store.composite(key).filter(x -> !x.active());
            Optional<CaliberChange> first =
                    store.changes(key).stream().findFirst().filter(c -> known(c, m, scope));
            if (d.isPresent() && first.isPresent()) {
                return d.get()
                        .toMetric(first.get().caliberId(), first.get().definition().expression());
            }
        }
        throw new BiException(ErrorCode.NOT_FOUND, "指标 " + key + " 不存在或你没有权限查看");
    }

    /**
     * Whether the user's tenant may know of a proposed version: it proposed it, or, for one stored
     * without a tenant, it can see what the version is computed from.
     */
    static boolean known(CaliberChange c, SemanticModel m, Scope scope) {
        String tenant = c.tenant();
        if (tenant != null) {
            return tenant.equals(scope.tenant());
        }
        String expression = c.definition().expression();
        return expression == null
                ? m.dataset(c.dataset()).isPresent()
                : MetricExpression.metrics(expression).stream()
                        .allMatch(k -> m.metric(k).isPresent());
    }

    private static boolean inspectable(SemanticModel m, Metric x, Scope scope) {
        return SemanticSearch.queryable(m, x, scope)
                || (Access.steward(scope)
                        && Boolean.TRUE.equals(x.offline())
                        && SemanticSearch.queryable(m, x.governed(x.owner(), false), scope));
    }

    public Replay compare(Scope scope, String key, int left, int right) {
        var model = semantics.current(scope);
        metric(model, key, scope);
        if (left == right) {
            throw DefinitionCheck.invalid("请选择两个不同版本");
        }
        // 仅在本次试算的内存副本中装入历史口径，绝不改变线上默认版本。
        var trial = model.toBuilder();
        for (int version : List.of(left, right)) {
            String id = key + "@v" + version;
            MetricCaliber caliber = model.caliber(id).orElse(null);
            if (caliber == null) {
                Access.requireSteward(scope);
                var pending =
                        store.change(id)
                                .filter(c -> c.open() && known(c, model, scope))
                                .orElseThrow(() -> DefinitionCheck.invalid("口径版本不存在"));
                caliber =
                        pending.definition()
                                .toCaliber(
                                        key,
                                        version,
                                        pending.dataset(),
                                        pending.reason(),
                                        CaliberStatus.DRAFT,
                                        null);
            }
            if (caliber.status() != CaliberStatus.ACTIVE) {
                Access.requireSteward(scope);
                trial.putCaliber(caliber.withStatus(CaliberStatus.ACTIVE, null));
            }
        }
        return replayer.compare(
                trial.build(), key, key + "@v" + left, key + "@v" + right, null, scope);
    }

    static @Nullable MetricCaliber current(SemanticModel m, Metric metric) {
        String id = metric.defaultCaliber();
        return id == null ? null : m.caliber(id).orElse(null);
    }

    private List<CaliberVersion> versions(
            SemanticModel m,
            Metric metric,
            @Nullable MetricCaliber current,
            @Nullable CaliberChange open,
            Scope scope) {
        Map<String, CaliberChange> stored = new LinkedHashMap<>();
        // Who proposed a shared metric's version in another tenant, and its test run, stay there.
        Set<String> elsewhere = new LinkedHashSet<>();
        store.changes(metric.key())
                .forEach(c -> {
                    if (known(c, m, scope)) {
                        stored.put(c.caliberId(), c);
                    } else {
                        elsewhere.add(c.caliberId());
                    }
                });
        List<MetricCaliber> calibers = new ArrayList<>(m.calibersOf(metric.key()));
        if (open != null && m.caliber(open.caliberId()).isEmpty()) {
            calibers.add(
                    open.definition()
                            .toCaliber(
                                    open.metric(),
                                    open.version(),
                                    open.dataset(),
                                    open.reason(),
                                    draft(open),
                                    null));
        }
        calibers.sort(Comparator.comparingInt(MetricCaliber::version));
        List<CaliberVersion> out = new ArrayList<>();
        MetricCaliber previous = null;
        List<CaliberSegment> timeline = CaliberTimeline.timeline(m, metric.key());
        for (MetricCaliber c : calibers) {
            CaliberChange s = stored.get(c.id());
            String approver = elsewhere.contains(c.id()) ? null : c.approver();
            boolean pending =
                    c.status() == CaliberStatus.DRAFT || c.status() == CaliberStatus.REVIEW;
            MetricCaliber base = pending ? current : previous;
            String status =
                    current != null && c.id().equals(current.id())
                            ? "current"
                            : c.status().name().toLowerCase(Locale.ROOT);
            out.add(
                    new CaliberVersion(
                            c.id(),
                            c.version(),
                            status,
                            Definition.of(c),
                            CaliberText.describe(c, m),
                            CaliberText.diff(base, c, m),
                            s == null ? c.scenario() : s.reason(),
                            s == null ? approver : s.proposedBy(),
                            s == null ? null : s.proposedAt(),
                            s == null ? null : s.submittedAt(),
                            s == null ? approver : s.reviewedBy(),
                            s == null ? null : s.reviewedAt(),
                            s == null ? null : s.reviewComment(),
                            s == null ? null : s.replay(),
                            pending ? draftApplies(c, current) : applies(c, timeline)));
            if (!pending) {
                previous = c;
            }
        }
        return out;
    }

    private static String applies(MetricCaliber c, List<CaliberSegment> timeline) {
        CaliberSegment s =
                timeline.stream()
                        .filter(x -> x.caliberId().equals(c.id()))
                        .findFirst()
                        .orElse(null);
        if (s == null) {
            return "不再适用";
        }
        boolean unknown = s.effectiveFrom() == null && c.effectiveFrom() == null && c.version() > 1;
        if (unknown) {
            return s.effectiveTo() == null ? "未记录生效日期" : "至 " + s.effectiveTo() + "（未记录开始日期）";
        }
        return TableFamily.dates(s.effectiveFrom(), s.effectiveTo());
    }

    private static String draftApplies(MetricCaliber c, @Nullable MetricCaliber current) {
        if (c.effectiveFrom() != null) {
            return TableFamily.dates(c.effectiveFrom(), null);
        }
        return current == null ? "全部日期" : "批准生效当天起";
    }

    private static CaliberStatus draft(CaliberChange c) {
        return c.status() == CaliberChange.Status.REVIEW
                ? CaliberStatus.REVIEW
                : CaliberStatus.DRAFT;
    }

    private MetricLineage lineage(
            SemanticModel m,
            Metric metric,
            @Nullable MetricCaliber current,
            @Nullable CaliberChange open) {
        MetricCaliber c = current;
        if (c == null && open != null) {
            c =
                    open.definition()
                            .toCaliber(
                                    open.metric(),
                                    open.version(),
                                    open.dataset(),
                                    "",
                                    CaliberStatus.DRAFT,
                                    null);
        }
        if (c == null) {
            return new MetricLineage("", "", "", "", List.of(), List.of());
        }
        String expression = c.expression();
        if (expression != null) {
            List<KeyName> inputs =
                    MetricExpression.metrics(expression).stream()
                            .map(k -> new KeyName(k, m.metric(k).map(Metric::name).orElse(k)))
                            .toList();
            return new MetricLineage("", "", "", "", List.of(), inputs);
        }
        Dataset ds = m.dataset(c.dataset()).orElse(null);
        if (ds == null) {
            return new MetricLineage(c.dataset(), c.dataset(), "", "", List.of(), List.of());
        }
        Set<String> keys = new LinkedHashSet<>();
        for (Aggregation a :
                java.util.Arrays.asList(c.aggregation(), c.numerator(), c.denominator())) {
            if (a != null) {
                keys.add(a.field());
            }
        }
        c.filters().forEach((FieldFilter f) -> keys.add(f.field()));
        keys.add(c.timeField());
        List<String> fields = new ArrayList<>();
        for (String k : keys) {
            ds.field(k)
                    .ifPresent(f ->
                            fields.add(CaliberText.field(k, ds) + "（" + column(f.expr()) + "）"));
        }
        return new MetricLineage(
                ds.key(), ds.name(), ds.dataSource(), ds.baseLabel(), fields, List.of());
    }

    private List<MetricUse> uses(SemanticModel m, String key, Scope scope) {
        List<MetricUse> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        collect(key, null, scope, out, seen);
        for (Metric x : m.metrics()) {
            if (x.dependsOn().contains(key)) {
                collect(x.key(), x.name(), scope, out, seen);
            }
        }
        return out;
    }

    private void collect(
            String metric,
            @Nullable String via,
            Scope scope,
            List<MetricUse> out,
            Set<String> seen) {
        boolean steward = Access.steward(scope);
        for (DependentAssetProvider p : assets) {
            for (AssetUse u : p.usesOf(metric)) {
                boolean mine = u.owner().equals(scope.userId());
                if (!u.tenant().equals(scope.tenant()) || !(steward || mine || u.shared())) {
                    continue;
                }
                if (seen.add(u.kind() + ":" + u.id())) {
                    out.add(new MetricUse(u.kind(), u.id(), u.title(), u.owner(), via));
                }
            }
        }
    }

    private static CaliberEditor editor(
            SemanticModel m,
            Metric metric,
            @Nullable MetricCaliber current,
            @Nullable CaliberChange open,
            Scope scope) {
        String dataset = current != null ? current.dataset() : open == null ? "" : open.dataset();
        Set<String> datasets = new LinkedHashSet<>(m.datasetsOf(metric.key()));
        if (!dataset.isEmpty()) {
            datasets.add(dataset);
        }
        Dataset ds = m.dataset(dataset).orElse(null);
        List<EditorField> fields = ds == null ? List.of() : editorFields(m, ds);
        List<KeyName> dims = dimensionsOf(m, datasets, scope);
        return new CaliberEditor(fields, dims, atomicMetrics(m, scope));
    }

    private static List<EditorField> editorFields(SemanticModel m, Dataset ds) {
        List<EditorField> fields = new ArrayList<>();
        for (Dataset.DatasetField f : ds.fields()) {
            String dim = f.dimension();
            List<String> values =
                    dim == null
                            ? List.of()
                            : m.dimension(dim).map(MetricQueries::valuesOf).orElse(List.of());
            fields.add(
                    new EditorField(
                            f.key(),
                            CaliberText.field(f.key(), ds),
                            f.semanticType().name(),
                            f.dataType(),
                            values));
        }
        return fields;
    }

    private static List<KeyName> dimensionsOf(SemanticModel m, Set<String> datasets, Scope scope) {
        List<KeyName> dims = new ArrayList<>();
        for (Dimension d : m.dimensions()) {
            boolean everywhere =
                    !datasets.isEmpty()
                            && datasets.stream()
                                    .allMatch(k ->
                                            m.dataset(k)
                                                    .flatMap(x -> x.fieldForDimension(d.key()))
                                                    .isPresent());
            if (everywhere && SemanticSearch.visible(m, d.domain(), scope)) {
                dims.add(new KeyName(d.key(), d.name()));
            }
        }
        return dims;
    }

    static List<KeyName> atomicMetrics(SemanticModel m, Scope scope) {
        return m.metrics().stream()
                .filter(x -> x.type() == MetricType.ATOMIC)
                .filter(x -> SemanticSearch.queryable(m, x, scope))
                .map(x -> new KeyName(x.key(), x.name()))
                .toList();
    }

    private static List<String> valuesOf(Dimension d) {
        return d.values().stream().map(Dimension.DimensionValue::value).limit(200).toList();
    }

    private static String candidateText(SemanticModel m, CompositeDefinition d, CaliberChange c) {
        return CaliberText.describe(
                c.definition()
                        .toCaliber(
                                d.key(), c.version(), c.dataset(), "", CaliberStatus.DRAFT, null),
                m);
    }

    /** {@code f.pay_amount} as {@code pay_amount}. */
    private static String column(String expr) {
        int dot = expr.indexOf('.');
        return dot < 0 ? expr : expr.substring(dot + 1);
    }

    static String domainName(SemanticModel m, String domain) {
        return m.domain(domain).map(Domain::name).orElse(domain);
    }

    static String type(MetricType t) {
        return t == MetricType.COMPOSITE ? "composite" : "atomic";
    }

    static String status(CaliberChange.Status s) {
        return s == CaliberChange.Status.REVIEW ? "review" : "draft";
    }
}

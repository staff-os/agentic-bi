package io.staffos.semantic.model;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * An immutable snapshot of the semantic layer. Each change produces a new snapshot with a higher
 * {@link #version()}, which is part of query cache keys.
 *
 * <p>Objects of the deployed YAML catalog are shared; what a tenant publishes belongs to it and is
 * recorded in {@link #owners()}. Anything done for a user reads {@link #forTenant}, which holds the
 * shared objects and the tenant's own.
 */
public final class SemanticModel {
    private final long version;
    private final Map<String, Domain> domains;
    private final Map<String, Metric> metrics;
    private final Map<String, MetricCaliber> calibers;
    private final Map<String, Dimension> dimensions;
    private final Map<String, Dataset> datasets;
    private final Map<String, DataSource> dataSources;
    private final Map<String, PhysicalTable> tables;
    private final Map<String, VerifiedQuery> verifiedQueries;
    private final Map<String, BusinessEvent> events;
    private final Map<String, OntologyAsset> ontologyAssets;
    private final Map<String, LogicalView> logicalViews;
    private final Map<String, UserMemory> userMemories;
    private final List<RowPolicy> rowPolicies;
    private final Map<String, String> owners;
    private final @Nullable String viewer;
    private final @Nullable SemanticModel whole;
    private final Map<String, SemanticModel> views = new ConcurrentHashMap<>();

    /** Kinds of objects a tenant can own. */
    public enum Owned {
        DATASET,
        DIMENSION,
        METRIC,
        TABLE,
        DATA_SOURCE,
        ONTOLOGY,
        LOGICAL_VIEW;

        String id(String key) {
            return name().toLowerCase(Locale.ROOT) + ":" + key;
        }
    }

    /** Owner of an object whose tenant is not known: no tenant sees it. */
    public static final String NOBODY = "";

    private static final String EVERYONE = "*";

    private SemanticModel(Builder b) {
        this.version = b.version;
        this.domains = io.staffos.common.Copies.map(b.domains);
        this.metrics = io.staffos.common.Copies.map(b.metrics);
        this.calibers = io.staffos.common.Copies.map(b.calibers);
        this.dimensions = io.staffos.common.Copies.map(b.dimensions);
        this.datasets = io.staffos.common.Copies.map(b.datasets);
        this.dataSources = io.staffos.common.Copies.map(b.dataSources);
        this.tables = io.staffos.common.Copies.map(b.tables);
        this.verifiedQueries = io.staffos.common.Copies.map(b.verifiedQueries);
        this.events = io.staffos.common.Copies.map(b.events);
        this.ontologyAssets = io.staffos.common.Copies.map(b.ontologyAssets);
        this.logicalViews = io.staffos.common.Copies.map(b.logicalViews);
        this.userMemories = io.staffos.common.Copies.map(b.userMemories);
        this.rowPolicies = List.copyOf(b.rowPolicies);
        // 新定义从一开始就要求显式归属。残缺的旧快照不能让定义变为全租户共享。
        for (String id : ontologyAssets.keySet()) {
            String key = Owned.ONTOLOGY.id(id);
            String tenant = b.owners.get(key);
            if (tenant == null || tenant.isBlank() || EVERYONE.equals(tenant)) {
                b.owners.put(key, NOBODY);
            }
        }
        for (String id : logicalViews.keySet()) {
            String key = Owned.LOGICAL_VIEW.id(id);
            String tenant = b.owners.get(key);
            if (tenant == null || tenant.isBlank() || EVERYONE.equals(tenant)) {
                b.owners.put(key, NOBODY);
            }
        }
        this.owners = Map.copyOf(b.owners);
        this.viewer = b.viewer;
        this.whole = b.whole;
    }

    /** Owning tenant by {@code kind:key}; objects that are not listed are shared. */
    public Map<String, String> owners() {
        return owners;
    }

    /** The tenant an object belongs to, or empty when it is shared. */
    public Optional<String> owner(Owned kind, String key) {
        return Optional.ofNullable(owners.get(kind.id(key)));
    }

    /** Whether an object is shared or belongs to the tenant. */
    public boolean ownedOrShared(Owned kind, String key, String tenant) {
        String owner = owners.get(kind.id(key));
        return owner == null || !owner.equals(NOBODY) && owner.equals(tenant);
    }

    /**
     * The model as one tenant may know it: shared objects and its own. Whatever is computed from
     * another tenant's object is left out too. The version stays the same.
     */
    public SemanticModel forTenant(String tenant) {
        if (owners.isEmpty() && verifiedQueries.values().stream().allMatch(q -> q.tenant() == null)
                || tenant.equals(viewer)) {
            return this;
        }
        return views.computeIfAbsent(tenant, this::view);
    }

    /**
     * The snapshot a tenant's view was made from. Only for checks that must cover every tenant, such
     * as whether a key is free or an object still in use; what it holds is never shown to the user.
     */
    public SemanticModel unfiltered() {
        return whole == null ? this : whole;
    }

    /** Whether an object exists in this snapshot. */
    public boolean has(Owned kind, String key) {
        return switch (kind) {
            case DATASET -> datasets.containsKey(key);
            case DIMENSION -> dimensions.containsKey(key);
            case METRIC -> metrics.containsKey(key);
            case TABLE -> tables.containsKey(key);
            case DATA_SOURCE -> dataSources.containsKey(key);
            case ONTOLOGY -> ontologyAssets.containsKey(key);
            case LOGICAL_VIEW -> logicalViews.containsKey(key);
        };
    }

    private SemanticModel view(String tenant) {
        Builder b = toBuilder();
        b.version = version;
        b.viewer = tenant;
        b.whole = unfiltered();
        b.datasets.keySet().removeIf(k -> !ownedOrShared(Owned.DATASET, k, tenant));
        b.logicalViews.keySet().removeIf(k -> !ownedOrShared(Owned.LOGICAL_VIEW, k, tenant));
        b.dimensions.keySet().removeIf(k -> !ownedOrShared(Owned.DIMENSION, k, tenant));
        b.metrics.keySet().removeIf(k -> !ownedOrShared(Owned.METRIC, k, tenant));
        unbind(b);
        b.calibers.values().removeIf(c -> hidden(datasets, b.datasets, c.dataset()));
        boolean changed = true;
        while (changed) {
            changed =
                    b.metrics
                            .values()
                            .removeIf(m ->
                                    hidden(calibers, b.calibers, m.defaultCaliber())
                                            || m.dependsOn().stream()
                                                    .anyMatch(d -> hidden(metrics, b.metrics, d)));
        }
        b.calibers.values().removeIf(c -> hidden(metrics, b.metrics, c.metric()));
        filterOntology(b, tenant);
        b.verifiedQueries
                .values()
                .removeIf(q ->
                        !q.visibleTo(tenant)
                                || q.metrics().stream()
                                        .anyMatch(m -> hidden(metrics, b.metrics, m)));
        // A table or source first registered by one tenant is also there for others that model on
        // it.
        Set<String> sources = new HashSet<>();
        Set<String> used = new HashSet<>();
        for (Dataset ds : b.datasets.values()) {
            sources.add(ds.dataSource());
            ds.baseTables().forEach(t -> used.add(tableId(ds.dataSource(), t)));
            ds.joins().forEach(j -> used.add(tableId(ds.dataSource(), j.table())));
        }
        b.tables
                .entrySet()
                .removeIf(e ->
                        !ownedOrShared(Owned.TABLE, e.getKey(), tenant)
                                && !used.contains(
                                        tableId(e.getValue().dataSource(), e.getValue().name())));
        b.tables.values().forEach(t -> sources.add(t.dataSource()));
        b.dataSources
                .keySet()
                .removeIf(
                        k -> !ownedOrShared(Owned.DATA_SOURCE, k, tenant) && !sources.contains(k));
        return b.build();
    }

    /** 先去掉无权查看的数据定义，再递归移除失去对象、事件或具体版本的关系。 */
    private void filterOntology(Builder b, String tenant) {
        b.ontologyAssets
                .values()
                .removeIf(a ->
                        !ownedOrShared(Owned.ONTOLOGY, a.id(), tenant)
                                || a.dataset() != null && !b.datasets.containsKey(a.dataset())
                                || !b.metrics.keySet().containsAll(a.metricRefs()));
        boolean removed;
        do {
            removed =
                    b.ontologyAssets
                            .values()
                            .removeIf(a ->
                                    a.references().stream()
                                            .anyMatch(ref -> {
                                                OntologyAsset target =
                                                        b.ontologyAssets.get(ref.id());
                                                return target == null
                                                        || ref.kind() != target.kind()
                                                        || ref.revision() != target.revision();
                                            }));
        } while (removed);
        for (String id : ontologyAssets.keySet()) {
            if (!b.ontologyAssets.containsKey(id)) {
                b.owners.remove(Owned.ONTOLOGY.id(id));
            }
        }
    }

    /**
     * Fields and levels that refer to a dimension the tenant may not know lose the reference. A
     * dimension with a row policy keeps it, so the policy still restricts the dataset.
     */
    private void unbind(Builder b) {
        b.datasets.replaceAll((k, ds) -> {
            List<Dataset.DatasetField> fields =
                    ds.fields().stream()
                            .map(f ->
                                    hidden(dimensions, b.dimensions, f.dimension())
                                                    && rowPolicies.stream()
                                                            .noneMatch(p ->
                                                                    p.dimension()
                                                                            .equals(f.dimension()))
                                            ? f.unbound()
                                            : f)
                            .toList();
            Dataset next = fields.equals(ds.fields()) ? ds : ds.withFields(fields);
            return resolveLogicalView(next, b.logicalViews);
        });
        b.dimensions.replaceAll(
                (k, d) -> hidden(dimensions, b.dimensions, d.parent()) ? d.withoutParent() : d);
    }

    /** 若数据集的主表名引用了当前空间可见且同数据源的独立逻辑视图，则将其 SQL 展开为来源子查询。 */
    public Dataset resolveLogicalView(Dataset ds) {
        return resolveLogicalView(ds, logicalViews);
    }

    private static Dataset resolveLogicalView(Dataset ds, Map<String, LogicalView> views) {
        if (ds.customSql() || ds.family() != null || ds.baseTable().isBlank()) {
            return ds;
        }
        LogicalView lv = views.get(ds.baseTable());
        if (lv == null || !lv.dataSource().equals(ds.dataSource()) || lv.sql().isBlank()) {
            return ds;
        }
        return ds.withBaseSql(lv.sql());
    }

    /** Whether the full model has the key but the filtered one no longer does. */
    private static boolean hidden(Map<String, ?> all, Map<String, ?> kept, @Nullable String key) {
        return key != null && all.containsKey(key) && !kept.containsKey(key);
    }

    private static String tableId(String dataSource, @Nullable String table) {
        return dataSource + "." + String.valueOf(table).toLowerCase(Locale.ROOT);
    }

    public long version() {
        return version;
    }

    public Collection<Domain> domains() {
        return domains.values();
    }

    public Optional<Domain> domain(String key) {
        return Optional.ofNullable(domains.get(key));
    }

    public Collection<Metric> metrics() {
        return metrics.values();
    }

    public Optional<Metric> metric(String key) {
        return Optional.ofNullable(metrics.get(key));
    }

    public Collection<MetricCaliber> calibers() {
        return calibers.values();
    }

    public Optional<MetricCaliber> caliber(String id) {
        return Optional.ofNullable(calibers.get(id));
    }

    /** All versions of one metric's calibers, oldest first. */
    public List<MetricCaliber> calibersOf(String metricKey) {
        return calibers.values().stream()
                .filter(c -> c.metric().equals(metricKey))
                .sorted(java.util.Comparator.comparingInt(MetricCaliber::version))
                .toList();
    }

    /**
     * Datasets a metric is computed on: its default caliber's dataset, or for a composite metric the
     * datasets of the metrics it uses. Empty for an unknown metric.
     */
    public List<String> datasetsOf(String metricKey) {
        var metric = metric(metricKey);
        String def = metric.map(Metric::defaultCaliber).orElse(null);
        var c = def == null ? java.util.Optional.<MetricCaliber>empty() : caliber(def);
        if (c.isEmpty()) {
            return calibersOf(metricKey).stream().map(MetricCaliber::dataset).distinct().toList();
        }
        String expression = c.get().expression();
        if (expression == null) {
            return List.of(c.get().dataset());
        }
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String dep : metric.get().dependsOn()) {
            if (!dep.equals(metricKey)) {
                out.addAll(datasetsOf(dep));
            }
        }
        return List.copyOf(out);
    }

    public Collection<Dimension> dimensions() {
        return dimensions.values();
    }

    public Optional<Dimension> dimension(String key) {
        return Optional.ofNullable(dimensions.get(key));
    }

    public Collection<Dataset> datasets() {
        return datasets.values();
    }

    public Optional<Dataset> dataset(String key) {
        return Optional.ofNullable(datasets.get(key));
    }

    public Collection<DataSource> dataSources() {
        return dataSources.values();
    }

    public Optional<DataSource> dataSource(String key) {
        return Optional.ofNullable(dataSources.get(key));
    }

    public Collection<PhysicalTable> tables() {
        return tables.values();
    }

    /** Physical table by data source and name (case-insensitive name). */
    public Optional<PhysicalTable> table(String dataSource, String name) {
        return tables.values().stream()
                .filter(t -> t.dataSource().equals(dataSource) && t.name().equalsIgnoreCase(name))
                .findFirst();
    }

    public Collection<VerifiedQuery> verifiedQueries() {
        return verifiedQueries.values();
    }

    /** The shared verified queries and the tenant's own; every read on behalf of a user uses this. */
    public List<VerifiedQuery> verifiedQueries(String tenant) {
        return verifiedQueries.values().stream().filter(q -> q.visibleTo(tenant)).toList();
    }

    public Optional<VerifiedQuery> verifiedQuery(String id) {
        return Optional.ofNullable(verifiedQueries.get(id));
    }

    public Collection<BusinessEvent> events() {
        return events.values();
    }

    public Collection<OntologyAsset> ontologyAssets() {
        return ontologyAssets.values();
    }

    public Optional<OntologyAsset> ontologyAsset(String id) {
        return Optional.ofNullable(ontologyAssets.get(id));
    }

    public Collection<LogicalView> logicalViews() {
        return logicalViews.values();
    }

    public Optional<LogicalView> logicalView(String key) {
        return Optional.ofNullable(logicalViews.get(key));
    }

    public Collection<UserMemory> userMemories() {
        return userMemories.values();
    }

    public UserMemory userMemory(String userId) {
        return userMemories.getOrDefault(userId, UserMemory.empty(userId));
    }

    public List<RowPolicy> rowPolicies() {
        return rowPolicies;
    }

    /** A builder seeded with this snapshot and version + 1. */
    public Builder toBuilder() {
        Builder b = new Builder();
        b.version = version + 1;
        b.domains.putAll(domains);
        b.metrics.putAll(metrics);
        b.calibers.putAll(calibers);
        b.dimensions.putAll(dimensions);
        b.datasets.putAll(datasets);
        b.dataSources.putAll(dataSources);
        b.tables.putAll(tables);
        b.verifiedQueries.putAll(verifiedQueries);
        b.events.putAll(events);
        b.ontologyAssets.putAll(ontologyAssets);
        b.logicalViews.putAll(logicalViews);
        b.userMemories.putAll(userMemories);
        b.rowPolicies.addAll(rowPolicies);
        b.owners.putAll(owners);
        return b;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Mutable builder; not thread-safe. */
    public static final class Builder {
        private long version = 1;
        private final Map<String, Domain> domains = new LinkedHashMap<>();
        private final Map<String, Metric> metrics = new LinkedHashMap<>();
        private final Map<String, MetricCaliber> calibers = new LinkedHashMap<>();
        private final Map<String, Dimension> dimensions = new LinkedHashMap<>();
        private final Map<String, Dataset> datasets = new LinkedHashMap<>();
        private final Map<String, DataSource> dataSources = new LinkedHashMap<>();
        private final Map<String, PhysicalTable> tables = new LinkedHashMap<>();
        private final Map<String, VerifiedQuery> verifiedQueries = new LinkedHashMap<>();
        private final Map<String, BusinessEvent> events = new LinkedHashMap<>();
        private final Map<String, OntologyAsset> ontologyAssets = new LinkedHashMap<>();
        private final Map<String, LogicalView> logicalViews = new LinkedHashMap<>();
        private final Map<String, UserMemory> userMemories = new LinkedHashMap<>();
        private final List<RowPolicy> rowPolicies = new java.util.ArrayList<>();
        private final Map<String, String> owners = new HashMap<>();
        private @Nullable String viewer;
        private @Nullable SemanticModel whole;

        private static <T> Map<String, T> index(Collection<T> items, Function<T, String> key) {
            return items.stream()
                    .collect(
                            Collectors.toMap(
                                    key, Function.identity(), (a, b) -> b, LinkedHashMap::new));
        }

        public Builder version(long v) {
            this.version = v;
            return this;
        }

        public Builder domains(Collection<Domain> items) {
            domains.putAll(index(items, Domain::key));
            return this;
        }

        public Builder metrics(Collection<Metric> items) {
            metrics.putAll(index(items, Metric::key));
            return this;
        }

        public Builder calibers(Collection<MetricCaliber> items) {
            calibers.putAll(index(items, MetricCaliber::id));
            return this;
        }

        public Builder dimensions(Collection<Dimension> items) {
            dimensions.putAll(index(items, Dimension::key));
            return this;
        }

        public Builder datasets(Collection<Dataset> items) {
            datasets.putAll(index(items, Dataset::key));
            return this;
        }

        public Builder dataSources(Collection<DataSource> items) {
            dataSources.putAll(index(items, DataSource::key));
            return this;
        }

        public Builder tables(Collection<PhysicalTable> items) {
            tables.putAll(index(items, t -> t.dataSource() + "." + t.name()));
            return this;
        }

        public Builder verifiedQueries(Collection<VerifiedQuery> items) {
            verifiedQueries.putAll(index(items, VerifiedQuery::id));
            return this;
        }

        public Builder events(Collection<BusinessEvent> items) {
            events.putAll(index(items, BusinessEvent::id));
            return this;
        }

        /** 恢复完整快照，归属从同一快照读取，缺少归属的定义在所有租户下隐藏。 */
        public Builder ontologyAssets(Collection<OntologyAsset> items) {
            for (OntologyAsset asset : items) {
                if (ontologyAssets.putIfAbsent(asset.id(), asset) != null) {
                    throw new IllegalArgumentException("业务定义标识重复");
                }
            }
            return this;
        }

        /** 将当前租户审核通过的修订放入下一版模型，禁止覆盖其他租户的定义。 */
        public Builder putOntologyAsset(OntologyAsset asset, String tenant) {
            OntologyAsset old = ontologyAssets.get(asset.id());
            if (tenant.isBlank()
                    || EVERYONE.equals(tenant)
                    || old != null && !tenant.equals(owners.get(Owned.ONTOLOGY.id(asset.id())))) {
                throw new IllegalArgumentException("业务定义归属不符");
            }
            if (old != null && (old.revision() >= asset.revision() || old.kind() != asset.kind())) {
                throw new IllegalArgumentException("业务定义类型或修订不符");
            }
            ontologyAssets.put(asset.id(), asset);
            return own(Owned.ONTOLOGY, asset.id(), tenant);
        }

        public Builder userMemories(Collection<UserMemory> items) {
            userMemories.putAll(index(items, UserMemory::userId));
            return this;
        }

        public Builder rowPolicies(Collection<RowPolicy> items) {
            rowPolicies.addAll(items);
            return this;
        }

        /** Replaces all recorded owners. */
        public Builder owners(Map<String, String> items) {
            owners.clear();
            owners.putAll(items);
            return this;
        }

        /** Records whom an object belongs to; null or {@code *} makes it shared. */
        public Builder own(Owned kind, String key, @Nullable String tenant) {
            if (tenant == null || EVERYONE.equals(tenant)) {
                owners.remove(kind.id(key));
            } else {
                owners.put(kind.id(key), tenant);
            }
            return this;
        }

        public Builder putMetric(Metric m) {
            metrics.put(m.key(), m);
            return this;
        }

        public Builder putCaliber(MetricCaliber c) {
            calibers.put(c.id(), c);
            return this;
        }

        public Builder putDimension(Dimension d) {
            dimensions.put(d.key(), d);
            return this;
        }

        public Builder putDataset(Dataset d) {
            datasets.put(d.key(), d);
            return this;
        }

        public Builder logicalViews(Collection<LogicalView> items) {
            logicalViews.clear();
            items.forEach(v -> logicalViews.put(v.key(), v));
            return this;
        }

        public Builder putLogicalView(LogicalView v) {
            logicalViews.put(v.key(), v);
            return this;
        }

        /** 标识是否已被不属于该租户的逻辑视图占用，归属不明的也算占用。 */
        public boolean logicalViewTaken(String key, String tenant) {
            return logicalViews.containsKey(key)
                    && !tenant.equals(owners.get(Owned.LOGICAL_VIEW.id(key)));
        }

        public Builder removeLogicalView(String key) {
            logicalViews.remove(key);
            own(Owned.LOGICAL_VIEW, key, null);
            return this;
        }

        public Builder removeDataset(String key) {
            datasets.remove(key);
            own(Owned.DATASET, key, null);
            return this;
        }

        public Builder putDataSource(DataSource d) {
            dataSources.put(d.key(), d);
            return this;
        }

        /** 文件删除时只清理不再被语义表或数据集引用的来源。 */
        public Builder removeUnusedDataSource(String key) {
            if (datasets.values().stream().noneMatch(ds -> ds.dataSource().equals(key))
                    && tables.values().stream().noneMatch(t -> t.dataSource().equals(key))) {
                dataSources.remove(key);
                own(Owned.DATA_SOURCE, key, null);
            }
            return this;
        }

        public boolean hasDataSource(String key) {
            return dataSources.containsKey(key);
        }

        public Builder putTable(PhysicalTable t) {
            tables.put(t.dataSource() + "." + t.name(), t);
            return this;
        }

        public Builder removeTable(String dataSource, String name) {
            tables.remove(dataSource + "." + name);
            own(Owned.TABLE, dataSource + "." + name, null);
            return this;
        }

        public boolean hasTable(String dataSource, String name) {
            return tables.containsKey(dataSource + "." + name);
        }

        /** Removes a metric and all its caliber versions. */
        public Builder removeMetric(String key) {
            metrics.remove(key);
            own(Owned.METRIC, key, null);
            calibers.values().removeIf(c -> c.metric().equals(key));
            return this;
        }

        public Builder removeDimension(String key) {
            dimensions.remove(key);
            own(Owned.DIMENSION, key, null);
            return this;
        }

        public Builder putVerifiedQuery(VerifiedQuery q) {
            verifiedQueries.put(q.id(), q);
            return this;
        }

        public Builder putUserMemory(UserMemory m) {
            userMemories.put(m.userId(), m);
            return this;
        }

        public SemanticModel build() {
            return new SemanticModel(this);
        }
    }
}

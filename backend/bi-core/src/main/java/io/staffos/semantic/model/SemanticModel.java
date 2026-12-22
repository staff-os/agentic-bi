package io.staffos.semantic.model;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * An immutable snapshot of the semantic layer. Each change produces a new snapshot with a higher
 * {@link #version()}, which is part of query cache keys.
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
  private final Map<String, UserMemory> userMemories;
  private final List<RowPolicy> rowPolicies;
  private final Map<String, BusinessTerm> terms;
  private final Map<String, UsageRule> rules;
  private final Map<String, SemanticModel> views = new java.util.concurrent.ConcurrentHashMap<>();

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
    this.userMemories = io.staffos.common.Copies.map(b.userMemories);
    this.rowPolicies = List.copyOf(b.rowPolicies);
    this.terms = io.staffos.common.Copies.map(b.terms);
    this.rules = io.staffos.common.Copies.map(b.rules);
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

  public Collection<UserMemory> userMemories() {
    return userMemories.values();
  }

  public UserMemory userMemory(String userId) {
    return userMemories.getOrDefault(userId, UserMemory.empty(userId));
  }

  public List<RowPolicy> rowPolicies() {
    return rowPolicies;
  }

  /** Every tenant's terms; reads on behalf of a user go through {@link #forTenant}. */
  public Collection<BusinessTerm> terms() {
    return terms.values();
  }

  public Optional<BusinessTerm> term(String id) {
    return Optional.ofNullable(terms.get(id));
  }

  /** The usage rules a tenant wrote. */
  public List<UsageRule> rules(String tenant) {
    return rules.values().stream().filter(r -> r.tenant().equals(tenant)).toList();
  }

  public Collection<UsageRule> rules() {
    return rules.values();
  }

  public Optional<UsageRule> rule(String id) {
    return Optional.ofNullable(rules.get(id));
  }

  /**
   * This snapshot in the words of one tenant: its terms are synonyms and aliases like any other. It
   * has the same version and is for reading questions, searching and showing the catalog. Never
   * publish from it, that would hand one tenant's words to all others.
   */
  public SemanticModel forTenant(String tenant) {
    return views.computeIfAbsent(tenant, this::inWordsOf);
  }

  private SemanticModel inWordsOf(String tenant) {
    List<BusinessTerm> own = terms.values().stream().filter(t -> t.visibleTo(tenant)).toList();
    if (own.isEmpty()) {
      return this;
    }
    Builder b = toBuilder().version(version);
    b.terms.clear();
    for (BusinessTerm t : own) {
      // 指标、维度或取值可能已被删除，此时用词不再起作用。
      switch (t.kind()) {
        case METRIC -> b.metrics.computeIfPresent(t.target(), (k, m) -> m.withSynonym(t.text()));
        case DIMENSION ->
            b.dimensions.computeIfPresent(t.target(), (k, d) -> d.withSynonym(t.text()));
        default ->
            b.dimensions.computeIfPresent(t.target(), (k, d) -> withValue(d, t.value(), t.text()));
      }
    }
    return b.build();
  }

  private static Dimension withValue(Dimension d, @Nullable String value, String text) {
    return value == null || d.findValue(value).isEmpty() ? d : d.withValueAlias(value, text);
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
    b.userMemories.putAll(userMemories);
    b.rowPolicies.addAll(rowPolicies);
    b.terms.putAll(terms);
    b.rules.putAll(rules);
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
    private final Map<String, UserMemory> userMemories = new LinkedHashMap<>();
    private final List<RowPolicy> rowPolicies = new java.util.ArrayList<>();
    private final Map<String, BusinessTerm> terms = new LinkedHashMap<>();
    private final Map<String, UsageRule> rules = new LinkedHashMap<>();

    private static <T> Map<String, T> index(Collection<T> items, Function<T, String> key) {
      return items.stream()
          .collect(Collectors.toMap(key, Function.identity(), (a, b) -> b, LinkedHashMap::new));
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

    public Builder userMemories(Collection<UserMemory> items) {
      userMemories.putAll(index(items, UserMemory::userId));
      return this;
    }

    public Builder rowPolicies(Collection<RowPolicy> items) {
      rowPolicies.addAll(items);
      return this;
    }

    public Builder terms(Collection<BusinessTerm> items) {
      terms.putAll(index(items, BusinessTerm::id));
      return this;
    }

    public Builder rules(Collection<UsageRule> items) {
      rules.putAll(index(items, UsageRule::id));
      return this;
    }

    public Builder putTerm(BusinessTerm t) {
      terms.put(t.id(), t);
      return this;
    }

    public Builder removeTerm(String id) {
      terms.remove(id);
      return this;
    }

    public Builder putRule(UsageRule r) {
      rules.put(r.id(), r);
      return this;
    }

    public Builder removeRule(String id) {
      rules.remove(id);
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

    public Builder removeDataset(String key) {
      datasets.remove(key);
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
      return this;
    }

    public boolean hasTable(String dataSource, String name) {
      return tables.containsKey(dataSource + "." + name);
    }

    /** Removes a metric and all its caliber versions. */
    public Builder removeMetric(String key) {
      metrics.remove(key);
      calibers.values().removeIf(c -> c.metric().equals(key));
      return this;
    }

    public Builder removeDimension(String key) {
      dimensions.remove(key);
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

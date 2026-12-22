package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.ColumnKind;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.ValueCount;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.ValueSpec;
import io.staffos.modeling.ReviewState.Finding;
import io.staffos.modeling.ReviewState.Kind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Compares published datasets with their data once a day: columns that changed type and dimension
 * values that were not there when the dataset was modeled. It only reports; the steward changes the
 * draft or ignores the finding.
 */
public final class DatasetReviews {
  static final Duration DAILY = Duration.ofDays(1);
  static final Duration RETRY = Duration.ofHours(1);

  /** Longer value lists are a sample, so a value missing from them says nothing. */
  static final int MAX_VALUES = 200;

  private static final int PER_DIMENSION = 50;
  private static final System.Logger LOG = System.getLogger(DatasetReviews.class.getName());

  /** Tells the people who edit a dataset about new findings. */
  @FunctionalInterface
  public interface Notifier {
    void found(DatasetRecord dataset, List<Finding> fresh);
  }

  private final ModelingService modeling;
  private final DatasetStore datasets;
  private final DataSourceService sources;
  private final ReviewStore store;
  private final Notifier notifier;
  private final Clock clock;

  public DatasetReviews(
      ModelingService modeling,
      DatasetStore datasets,
      DataSourceService sources,
      ReviewStore store,
      Notifier notifier,
      Clock clock) {
    this.modeling = modeling;
    this.datasets = datasets;
    this.sources = sources;
    this.store = store;
    this.notifier = notifier;
    this.clock = clock;
  }

  /**
   * What a steward still has to look at.
   *
   * @param findings differences the draft does not cover and nobody ignored
   * @param checkedAt last complete check; null when there was none
   */
  public record Review(List<Finding> findings, @Nullable Instant checkedAt) {
    public Review {
      findings = List.copyOf(findings);
    }
  }

  /** Checks the datasets that are due; returns how many. Called every minute. */
  public int tick() {
    int checked = 0;
    for (DatasetRecord r : datasets.list(DataSourceRecord.ALL_TENANTS)) {
      if (r.published() != null && due(store.find(r.key()).orElse(null))) {
        check(r);
        checked++;
      }
    }
    return checked;
  }

  private boolean due(@Nullable ReviewState s) {
    if (s == null) {
      return true;
    }
    boolean complete = s.attemptedAt().equals(s.checkedAt());
    return !s.attemptedAt().plus(complete ? DAILY : RETRY).isAfter(clock.instant());
  }

  /** Open findings per dataset of a tenant; datasets without any are left out. */
  public Map<String, Integer> open(String tenant) {
    Map<String, ReviewState> states = new HashMap<>();
    store.list().forEach(s -> states.put(s.dataset(), s));
    Map<String, Integer> out = new LinkedHashMap<>();
    for (DatasetRecord r : datasets.list(tenant)) {
      ReviewState s = states.get(r.key());
      int n = s == null ? 0 : open(r.draft(), s).size();
      if (n > 0) {
        out.put(r.key(), n);
      }
    }
    return out;
  }

  /** Findings of one dataset; none for datasets managed in code. */
  public Review get(String tenant, String key) {
    Optional<DatasetRecord> r = modeling.find(tenant, key);
    Optional<ReviewState> s = r.flatMap(x -> store.find(x.key()));
    if (r.isEmpty() || s.isEmpty()) {
      return new Review(List.of(), null);
    }
    return new Review(open(r.get().draft(), s.get()), s.get().checkedAt());
  }

  /** Checks one published dataset now. */
  public Review checkNow(String tenant, String key) {
    DatasetRecord r = published(tenant, key);
    if (!check(r)) {
      throw new BiException(ErrorCode.INVALID_QUERY, "检查没有完成，请确认数据源可以连接后重试");
    }
    return get(tenant, key);
  }

  /** Leaves findings as they are; they do not come back unless the data changes again. */
  public Review ignore(String tenant, String key, List<String> ids) {
    DatasetRecord r = published(tenant, key);
    ReviewState s =
        store
            .find(r.key())
            .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "数据集 " + key + " 还没有检查过"));
    Set<String> known = new HashSet<>();
    s.findings().forEach(f -> known.add(f.id()));
    Set<String> ignored = new HashSet<>(s.ignored());
    ids.stream().filter(known::contains).forEach(ignored::add);
    store.save(
        new ReviewState(
            s.dataset(), s.findings(), List.copyOf(ignored), s.checkedAt(), s.attemptedAt()));
    return get(tenant, key);
  }

  private DatasetRecord published(String tenant, String key) {
    return modeling
        .find(tenant, key)
        .filter(r -> r.published() != null)
        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "已发布的数据集 " + key + " 不存在"));
  }

  /** Compares one dataset with its data; false when part of it could not be read. */
  boolean check(DatasetRecord r) {
    DatasetSpec spec = java.util.Objects.requireNonNull(r.published());
    List<Finding> before = store.find(r.key()).map(ReviewState::findings).orElse(List.of());
    List<Finding> found = new ArrayList<>();
    boolean complete = true;
    try {
      found.addAll(types(r.tenant(), spec));
    } catch (RuntimeException e) {
      complete = failed(r, "column types", e);
      before.stream().filter(f -> f.kind() == Kind.TYPE).forEach(found::add);
    }
    for (DimensionSpec d : spec.dimensions()) {
      try {
        found.addAll(values(r, spec, d));
      } catch (RuntimeException e) {
        // 读不到数据时沿用上次结论，不当作已经恢复。
        complete = failed(r, "values of " + d.key(), e);
        before.stream()
            .filter(f -> f.kind() == Kind.VALUE && f.target().equals(d.key()))
            .forEach(found::add);
      }
    }
    ReviewState old = store.find(r.key()).orElse(null);
    List<String> ignored = old == null ? List.of() : old.ignored();
    Instant now = clock.instant();
    ReviewState next =
        new ReviewState(
            r.key(), found, ignored, complete ? now : old == null ? null : old.checkedAt(), now);
    store.save(next);
    Set<String> known = new HashSet<>();
    before.forEach(f -> known.add(f.id()));
    List<Finding> fresh =
        open(r.draft(), next).stream().filter(f -> !known.contains(f.id())).toList();
    if (!fresh.isEmpty()) {
      notifier.found(r, fresh);
    }
    return complete;
  }

  private static boolean failed(DatasetRecord r, String what, RuntimeException e) {
    LOG.log(
        System.Logger.Level.WARNING,
        "Review of dataset {0}, {1}, failed: {2}",
        r.key(),
        what,
        e.getMessage());
    return false;
  }

  private List<Finding> types(String tenant, DatasetSpec spec) {
    DataSourceRecord source = sources.get(tenant, spec.dataSource());
    Map<String, String> now = new HashMap<>();
    add(now, spec.base().alias(), SqlDatasets.baseMeta(sources, tenant, source, spec));
    List<TableMeta> tables = sources.tables(tenant, source.key());
    for (DatasetSpec.JoinSpec j : spec.joins()) {
      tables.stream()
          .filter(t -> t.name().equalsIgnoreCase(j.table()))
          .findFirst()
          .ifPresent(t -> add(now, j.alias(), t));
    }
    List<Finding> out = new ArrayList<>();
    for (FieldSpec f : spec.fields()) {
      // 缺少的列由元数据同步检查负责提醒。
      String type = f.calculated() ? null : now.get(column(f.alias(), f.column()));
      if (type != null && ColumnKind.differs(f.dataType(), type)) {
        out.add(new Finding(Kind.TYPE, f.key(), f.name(), f.dataType(), type));
      }
    }
    return out;
  }

  private static void add(Map<String, String> types, String alias, TableMeta table) {
    table.columns().forEach(c -> types.put(column(alias, c.name()), c.dataType()));
  }

  private static String column(String alias, String name) {
    return alias + "." + name.toLowerCase(Locale.ROOT);
  }

  private List<Finding> values(DatasetRecord r, DatasetSpec spec, DimensionSpec d) {
    Set<String> known = new HashSet<>();
    d.values().forEach((ValueSpec v) -> known.add(v.value()));
    FieldSpec field =
        spec.fields().stream()
            .filter(f -> d.key().equals(f.dimension()) && !f.calculated() && !f.hidden())
            .findFirst()
            .orElse(null);
    if (known.isEmpty()
        || known.size() >= MAX_VALUES
        || field == null
        || field.sensitivity() >= FieldInference.PERSONAL) {
      return List.of();
    }
    List<ValueCount> now =
        modeling.calculated().distinct(r.tenant(), r.key(), spec, field, MAX_VALUES + 1);
    if (now.size() > MAX_VALUES) {
      return List.of();
    }
    return now.stream()
        .map(ValueCount::value)
        .filter(v -> !v.isBlank() && !known.contains(v))
        .limit(PER_DIMENSION)
        .map(v -> new Finding(Kind.VALUE, d.key(), d.name(), "", v))
        .toList();
  }

  /** Findings nobody ignored and the draft does not already cover. */
  private static List<Finding> open(DatasetSpec draft, ReviewState s) {
    return s.findings().stream()
        .filter(f -> !s.ignored().contains(f.id()) && applies(draft, f))
        .toList();
  }

  private static boolean applies(DatasetSpec draft, Finding f) {
    return switch (f.kind()) {
      case TYPE ->
          draft
              .field(f.target())
              .filter(x -> ColumnKind.differs(x.dataType(), f.now()))
              .isPresent();
      case VALUE ->
          draft
              .dimension(f.target())
              .filter(d -> d.values().stream().noneMatch(v -> v.value().equals(f.now())))
              .isPresent();
    };
  }
}

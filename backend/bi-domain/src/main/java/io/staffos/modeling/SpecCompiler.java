package io.staffos.modeling;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/**
 * Compiles a draft into semantic layer objects and applies it to a model builder. Applying first
 * removes what the previously published version created, so publishing again replaces it cleanly.
 *
 * <p>Metrics that already exist keep their caliber versions: once published, a metric's computation
 * is changed through caliber governance, not here. Only its descriptive attributes (name, synonyms,
 * description, unit, format, polarity) follow the draft.
 */
public final class SpecCompiler {

  private SpecCompiler() {}

  /** 试算、发布检查和影响分析共用相同的候选快照。 */
  static SemanticModel candidate(
      SemanticModel current,
      DatasetSpec draft,
      @Nullable DatasetSpec previous,
      DataSourceType type,
      List<TableMeta> tables,
      String tenant,
      String user,
      Clock clock) {
    return apply(
            current.toBuilder(),
            current,
            draft,
            previous,
            type,
            tables,
            tenant,
            user,
            LocalDate.now(clock))
        .build();
  }

  static String from(Dataset ds) {
    StringBuilder sb = new StringBuilder(ds.fromSource() + " " + ds.baseAlias());
    for (Dataset.Join j : ds.joins()) {
      sb.append(j.type() == JoinType.LEFT ? " LEFT JOIN " : " JOIN ")
          .append(j.table())
          .append(' ')
          .append(j.alias())
          .append(" ON ")
          .append(j.on());
    }
    return sb.toString();
  }

  /** The semantic dialect for a data source type. */
  public static String dialect(DataSourceType type) {
    return switch (type) {
      case MYSQL -> "mysql";
      case POSTGRESQL -> "postgres";
      case STARROCKS, DORIS -> "starrocks";
      case SQLSERVER -> "sqlserver";
      case ORACLE -> "oracle";
      case CLICKHOUSE -> "clickhouse";
      case H2, FILE -> "h2";
      default -> throw new IllegalArgumentException("Unsupported type for modeling: " + type);
    };
  }

  /** The semantic dataset a draft publishes as, in H2 SQL (enough for keys and structure). */
  public static Dataset dataset(DatasetSpec spec) {
    return dataset(spec, "h2");
  }

  /**
   * The semantic dataset a draft publishes as; hidden fields are left out. Calculated fields become
   * SQL expressions in the dialect; one that does not translate is left out (the validator reports
   * why).
   */
  public static Dataset dataset(DatasetSpec spec, String dialect) {
    List<Dataset.Join> joins = new ArrayList<>();
    for (JoinSpec j : spec.joins()) {
      joins.add(new Dataset.Join(j.table(), j.alias(), on(spec, j), j.cardinality(), j.type()));
    }
    List<DatasetField> fields = new ArrayList<>();
    for (FieldSpec f : spec.fields()) {
      if (f.hidden() && !f.key().equals(spec.timeField()) && !usedByMetrics(spec, f.key())) {
        continue;
      }
      String description = f.description().isBlank() ? f.name() : f.name() + "：" + f.description();
      if (!f.calculated()) {
        fields.add(
            new DatasetField(
                f.key(),
                f.alias() + "." + f.column(),
                f.dataType(),
                f.role(),
                f.sensitivity(),
                f.dimension(),
                description));
        continue;
      }
      try {
        CalcSql.Rendered r = CalcSql.render(spec, f, dialect);
        fields.add(
            new DatasetField(
                f.key(),
                r.sql(),
                CalcSql.dataType(r.type()),
                f.role(),
                Math.max(f.sensitivity(), r.sensitivity()),
                f.dimension(),
                description,
                r.uses()));
      } catch (CalcExpression.CalcError e) {
        // Left out: SpecValidator blocks publishing with the reason.
      }
    }
    DatasetType dsType =
        spec.base().customSql()
            ? DatasetType.SQL_VIEW
            : spec.joins().isEmpty() ? DatasetType.SINGLE_TABLE : DatasetType.STAR;
    return new Dataset(
        spec.key(),
        spec.name(),
        spec.domain(),
        dsType,
        spec.grain(),
        spec.dataSource(),
        spec.base().table(),
        spec.base().alias(),
        joins,
        Objects.requireNonNullElse(spec.timeField(), ""),
        spec.freshnessSla(),
        fields,
        spec.base().sql());
  }

  /** The join condition, e.g. {@code f.region_code = r.region_code}. */
  public static String on(DatasetSpec spec, JoinSpec j) {
    StringJoiner on = new StringJoiner(" AND ");
    for (var k : j.keys()) {
      on.add(
          spec.base().alias() + "." + k.baseColumn() + " = " + j.alias() + "." + k.lookupColumn());
    }
    return on.toString();
  }

  /**
   * Applies a draft to a builder.
   *
   * @param b builder seeded with the current model
   * @param spec the draft to publish
   * @param previous the version published before, whose dimensions and metrics are replaced
   * @param type the data source's type
   * @param tables synced tables of the data source, for physical table metadata
   * @param tenant whom the dataset, its dimensions and metrics belong to; {@code *} for everyone
   * @param owner recorded as metric owner and caliber approver
   * @param today first effective day of new calibers
   */
  public static SemanticModel.Builder apply(
      SemanticModel.Builder b,
      SemanticModel current,
      DatasetSpec spec,
      @Nullable DatasetSpec previous,
      DataSourceType type,
      List<TableMeta> tables,
      String tenant,
      String owner,
      LocalDate today) {
    if (previous != null) {
      remove(b, current, previous, spec);
    }
    if (!b.hasDataSource(spec.dataSource())) {
      b.putDataSource(new DataSource(spec.dataSource(), dialect(type), ""))
          .own(Owned.DATA_SOURCE, spec.dataSource(), tenant);
    }
    for (DimensionSpec d : spec.dimensions()) {
      b.putDimension(
          new Dimension(
              d.key(),
              d.name(),
              d.synonyms(),
              spec.domain(),
              d.type(),
              d.parent(),
              d.values().stream()
                  .map(v -> new Dimension.DimensionValue(v.value(), v.aliases(), v.label()))
                  .toList()));
    }
    b.putDataset(dataset(spec, dialect(type)));
    for (MetricSpec m : spec.metrics()) {
      putMetric(b, current, spec, m, owner, today);
    }
    putTables(b, spec, tables, tenant);
    own(b, current, spec, previous, tenant);
    return b;
  }

  /** Records the tenant; a key the deployed catalog already defines stays shared. */
  private static void own(
      SemanticModel.Builder b,
      SemanticModel current,
      DatasetSpec spec,
      @Nullable DatasetSpec previous,
      String tenant) {
    if (previous != null || !shared(current, Owned.DATASET, spec.key())) {
      b.own(Owned.DATASET, spec.key(), tenant);
    }
    for (DimensionSpec d : spec.dimensions()) {
      if (previous != null && previous.dimension(d.key()).isPresent()
          || !shared(current, Owned.DIMENSION, d.key())) {
        b.own(Owned.DIMENSION, d.key(), tenant);
      }
    }
    for (MetricSpec m : spec.metrics()) {
      if (previous != null && previous.metric(m.key()).isPresent()
          || !shared(current, Owned.METRIC, m.key())) {
        b.own(Owned.METRIC, m.key(), tenant);
      }
    }
  }

  private static boolean shared(SemanticModel model, Owned kind, String key) {
    return model.has(kind, key) && model.owner(kind, key).isEmpty();
  }

  /** Removes everything a published version created, keeping what {@code next} still defines. */
  static void remove(
      SemanticModel.Builder b,
      SemanticModel current,
      DatasetSpec previous,
      @Nullable DatasetSpec next) {
    b.removeDataset(previous.key());
    for (DimensionSpec d : previous.dimensions()) {
      if (next == null || next.dimension(d.key()).isEmpty()) {
        b.removeDimension(d.key());
      }
    }
    for (MetricSpec m : previous.metrics()) {
      if (next == null || next.metric(m.key()).isEmpty()) {
        b.removeMetric(m.key());
      }
    }
    for (String alias : previous.aliases()) {
      if (alias.equals(previous.base().alias()) && previous.base().customSql()) {
        continue;
      }
      String table = previous.tableOf(alias).orElseThrow();
      current
          .table(previous.dataSource(), table)
          .filter(t -> MODELED.equals(t.description()))
          .ifPresent(t -> b.removeTable(t.dataSource(), t.name()));
    }
  }

  /** Marks physical tables registered by modeling, so YAML-defined ones are never touched. */
  static final String MODELED = "由数据集建模登记";

  private static void putMetric(
      SemanticModel.Builder b,
      SemanticModel current,
      DatasetSpec spec,
      MetricSpec m,
      String owner,
      LocalDate today) {
    var existing = current.metric(m.key());
    String caliberId = m.key() + "@v1";
    if (existing.isPresent() && existing.get().defaultCaliber() != null) {
      caliberId = Objects.requireNonNull(existing.get().defaultCaliber());
    } else {
      b.putCaliber(
          new MetricCaliber(
              caliberId,
              m.key(),
              1,
              spec.key(),
              agg(m.aggregation()),
              agg(m.numerator()),
              agg(m.denominator()),
              m.filters().stream()
                  .map(f -> new FieldFilter(f.field(), f.op(), List.<Object>copyOf(f.values())))
                  .toList(),
              Objects.requireNonNullElse(spec.timeField(), ""),
              m.additivity(),
              "数据集 " + spec.name(),
              today,
              null,
              CaliberStatus.ACTIVE,
              owner,
              null));
    }
    b.putMetric(
        new Metric(
            m.key(),
            m.name(),
            m.synonyms(),
            m.description(),
            spec.domain(),
            MetricType.ATOMIC,
            m.unit(),
            m.format(),
            m.polarity(),
            caliberId,
            existing.map(Metric::owner).orElse(owner),
            List.of(),
            existing.map(Metric::offline).orElse(null)));
  }

  private static @Nullable Aggregation agg(@Nullable AggSpec a) {
    return a == null ? null : new Aggregation(a.function(), a.field());
  }

  /** Registers column sensitivity for the tables used, unless the YAML model defines them. */
  private static void putTables(
      SemanticModel.Builder b, DatasetSpec spec, List<TableMeta> tables, String tenant) {
    for (String alias : spec.aliases()) {
      if (alias.equals(spec.base().alias()) && spec.base().customSql()) {
        continue;
      }
      String table = spec.tableOf(alias).orElseThrow();
      if (b.hasTable(spec.dataSource(), table)) {
        continue;
      }
      TableMeta meta =
          tables.stream().filter(t -> t.name().equalsIgnoreCase(table)).findFirst().orElse(null);
      if (meta == null) {
        continue;
      }
      Map<String, Integer> sensitivity = new HashMap<>();
      for (FieldSpec f : spec.fields()) {
        if (!f.calculated() && f.alias().equals(alias)) {
          sensitivity.merge(f.column(), f.sensitivity(), Math::max);
        }
      }
      List<PhysicalTable.Column> cols = new ArrayList<>();
      Set<String> seen = new HashSet<>();
      for (TableMeta.Column c : meta.columns()) {
        String name = c.name().toLowerCase(java.util.Locale.ROOT);
        if (seen.add(name)) {
          cols.add(
              new PhysicalTable.Column(
                  name,
                  c.dataType(),
                  sensitivity.getOrDefault(name, 0),
                  Objects.toString(c.remarks(), "")));
        }
      }
      b.putTable(new PhysicalTable(spec.dataSource(), meta.name(), MODELED, cols, Map.of()))
          .own(Owned.TABLE, spec.dataSource() + "." + meta.name(), tenant);
    }
  }

  /** Whether a metric of the spec aggregates or filters on the field. */
  static boolean usedByMetrics(DatasetSpec spec, String field) {
    for (MetricSpec m : spec.metrics()) {
      for (AggSpec a : java.util.Arrays.asList(m.aggregation(), m.numerator(), m.denominator())) {
        if (a != null && a.field().equals(field)) {
          return true;
        }
      }
      if (m.filters().stream().anyMatch(f -> f.field().equals(field))) {
        return true;
      }
    }
    return false;
  }
}

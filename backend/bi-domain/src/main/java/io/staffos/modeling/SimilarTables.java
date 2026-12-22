package io.staffos.modeling;

import io.staffos.datasource.ColumnKind;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.TableSize;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Finds tables that look like copies of one another: the same columns, or the same name with a
 * backup or date suffix. Building on the wrong copy gives plausible but wrong figures.
 */
public final class SimilarTables {
  private static final int MIN_SHARED = 3;
  private static final double MIN_OVERLAP = 0.7;
  private static final double MIN_CONTAINED = 0.8;
  private static final int MAX_TABLES = 3;
  private static final Pattern COPY =
      Pattern.compile(
          "(.+?)(?:_(?:old|bak|backup|tmp|temp|copy|his|hist|history|archive|v\\d+)\\d*"
              + "|_?\\d{6,8})");

  private final DataSourceService sources;

  public SimilarTables(DataSourceService sources) {
    this.sources = sources;
  }

  /**
   * A table like the chosen one.
   *
   * @param schema schema
   * @param name name
   * @param remarks comment
   * @param copy its name marks it as a backup, history or one day's data
   * @param rows row count; null when unknown
   * @param latest last value of its time column; null when unknown
   * @param shared columns both have
   * @param missing columns only the chosen table has
   * @param extra columns only this table has
   */
  public record Similar(
      String schema,
      String name,
      @Nullable String remarks,
      boolean copy,
      @Nullable Long rows,
      @Nullable String latest,
      int shared,
      List<String> missing,
      List<String> extra) {
    public Similar {
      missing = List.copyOf(missing);
      extra = List.copyOf(extra);
    }
  }

  /**
   * What to compare the chosen table with.
   *
   * @param copy the chosen table itself is named like a copy of one of them
   * @param rows its row count; null when unknown
   * @param latest last value of its time column; null when unknown
   * @param total how many similar tables there are
   * @param tables the closest of them
   */
  public record Comparison(
      boolean copy, @Nullable Long rows, @Nullable String latest, int total, List<Similar> tables) {
    public Comparison {
      tables = List.copyOf(tables);
    }
  }

  /** Compares a synced table with the others of its source; sizes are read only when needed. */
  public Comparison of(String tenant, String dataSource, String schema, String name) {
    TableMeta table = sources.table(tenant, dataSource, schema, name);
    List<Close> close = close(table, sources.tables(tenant, dataSource));
    if (close.isEmpty()) {
      return new Comparison(false, null, null, 0, List.of());
    }
    List<Similar> out = new ArrayList<>();
    for (Close c : close.subList(0, Math.min(MAX_TABLES, close.size()))) {
      TableMeta t = c.table();
      TableSize size = sources.size(tenant, dataSource, t, timeColumn(t));
      Set<String> mine = columns(table);
      Set<String> theirs = columns(t);
      out.add(
          new Similar(
              t.schema(),
              t.name(),
              t.remarks(),
              c.sameName() && !stem(t.name()).equals(lower(t.name())),
              size.rows(),
              size.latest(),
              c.shared(),
              mine.stream().filter(x -> !theirs.contains(x)).toList(),
              theirs.stream().filter(x -> !mine.contains(x)).toList()));
    }
    TableSize own = sources.size(tenant, dataSource, table, timeColumn(table));
    boolean copy =
        !stem(name).equals(lower(name)) && close.stream().anyMatch(SimilarTables.Close::sameName);
    return new Comparison(copy, own.rows(), own.latest(), close.size(), out);
  }

  /**
   * A close table, how many columns are shared, and whether only a suffix tells the names apart.
   */
  record Close(TableMeta table, int shared, double overlap, boolean sameName) {}

  static List<Close> close(TableMeta table, List<TableMeta> all) {
    Set<String> mine = columns(table);
    List<Close> out = new ArrayList<>();
    for (TableMeta other : all) {
      if (other.schema().equals(table.schema()) && other.name().equals(table.name())) {
        continue;
      }
      Set<String> theirs = columns(other);
      int shared = (int) mine.stream().filter(theirs::contains).count();
      int narrow = Math.min(mine.size(), theirs.size());
      int wide = Math.max(mine.size(), theirs.size());
      double overlap = shared == 0 ? 0 : (double) shared / (mine.size() + theirs.size() - shared);
      boolean sameName = stem(other.name()).equals(stem(table.name())) && shared * 2 >= narrow;
      boolean contained = shared >= MIN_CONTAINED * narrow && wide <= 2 * narrow;
      if ((sameName && shared > 0)
          || (shared >= MIN_SHARED && (overlap >= MIN_OVERLAP || contained))) {
        out.add(new Close(other, shared, overlap, sameName));
      }
    }
    out.sort(
        Comparator.comparing((Close c) -> !c.sameName())
            .thenComparing(Comparator.comparingDouble(Close::overlap).reversed())
            .thenComparing(c -> c.table().qualifiedName()));
    return out;
  }

  /** The name without backup, history and date suffixes. */
  static String stem(String name) {
    String out = lower(name);
    for (Matcher m = COPY.matcher(out); m.matches(); m = COPY.matcher(out)) {
      out = m.group(1);
    }
    return out;
  }

  private static @Nullable String timeColumn(TableMeta t) {
    List<TableMeta.Column> times =
        t.columns().stream()
            .filter(c -> {
              ColumnKind k = ColumnKind.of(c.dataType());
              return k == ColumnKind.DATE || k == ColumnKind.TIMESTAMP;
            })
            .toList();
    return times.stream()
        .filter(c -> FieldInference.TIME_NAMES.contains(lower(c.name())))
        .findFirst()
        .or(() -> times.stream().findFirst())
        .map(TableMeta.Column::name)
        .orElse(null);
  }

  private static Set<String> columns(TableMeta t) {
    Set<String> out = new LinkedHashSet<>();
    t.columns().forEach(c -> out.add(lower(c.name())));
    return out;
  }

  private static String lower(String s) {
    return s.toLowerCase(Locale.ROOT);
  }
}

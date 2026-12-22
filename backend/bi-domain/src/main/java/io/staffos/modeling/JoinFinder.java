package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.ColumnKind;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.JoinPair;
import io.staffos.datasource.JoinSearch;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Recommends lookup joins from the values in the data, for columns whose names do not match. It
 * only recommends: the steward adds the join, and it is checked again before publishing.
 */
public final class JoinFinder {
  private static final int MAX_PAIRS = 400;
  private static final int MAX_OPTIONS = 10;
  private static final int PER_TABLE = 3;
  private static final Pattern FACT = Pattern.compile("(?i)^(fct|fact|dwd|dws|ads|ods|stg|raw)_.*");
  private static final Pattern DIM = Pattern.compile("(?i)^(dim|dmt)_.*");
  private static final Pattern NOTES = Pattern.compile("(?i).*(desc|remark|comment|note|memo).*");
  private static final Set<String> GENERIC =
      Set.of(
          "id", "code", "key", "no", "num", "name", "type", "status", "dim", "dmt", "fct", "fact",
          "dwd", "dws", "ads", "ods", "tbl", "di", "df", "info", "t");

  private final ModelingService modeling;
  private final DataSourceService sources;

  public JoinFinder(ModelingService modeling, DataSourceService sources) {
    this.modeling = modeling;
    this.sources = sources;
  }

  /**
   * A recommended join.
   *
   * @param table lookup table
   * @param remarks its comment
   * @param baseColumn base table column
   * @param lookupColumn lookup table column, unique in the data
   * @param sampled distinct base values compared
   * @param matched how many of them the lookup table has
   * @param matchRate matched share, 0..1
   * @param examples values both have; empty when the user may not see them
   */
  public record JoinOption(
      String table,
      @Nullable String remarks,
      String baseColumn,
      String lookupColumn,
      int sampled,
      int matched,
      double matchRate,
      List<String> examples) {
    public JoinOption {
      examples = List.copyOf(examples);
    }
  }

  /**
   * What was found.
   *
   * @param options best first
   * @param unchecked column pairs left out because time ran out or a probe failed
   */
  public record Found(List<JoinOption> options, int unchecked) {
    public Found {
      options = List.copyOf(options);
    }
  }

  /**
   * Looks for joins of the (unsaved) draft.
   *
   * @param only the lookup table to look at; null for every table of the source but fact tables
   */
  public Found find(
      String tenant, String key, DatasetSpec draft, @Nullable String only, Scope scope) {
    DataSourceRecord source = modeling.sourceOf(tenant, key, draft);
    DataSourceType type = ModelingService.modelable(source);
    List<TableMeta> lookups = lookups(sources.tables(tenant, source.key()), draft, only, type);
    if (only != null && lookups.isEmpty()) {
      throw new BiException(ErrorCode.NOT_FOUND, "表 " + only + " 不存在或已在数据集中");
    }
    List<JoinPair> all = pairs(draft, lookups, type);
    List<JoinPair> pairs = all.subList(0, Math.min(MAX_PAIRS, all.size()));
    boolean sql = draft.base().customSql();
    String base = sql ? Objects.requireNonNull(draft.base().sql()) : draft.base().table();
    JoinSearch search = sources.findJoins(tenant, source.key(), base, sql, pairs);
    Map<String, TableMeta> byName = new HashMap<>();
    lookups.forEach(t -> byName.put(t.name(), t));
    Map<String, Integer> perTable = new HashMap<>();
    List<JoinOption> out = new ArrayList<>();
    List<JoinSearch.Match> ranked = new ArrayList<>(search.matches());
    ranked.sort(
        Comparator.comparing((JoinSearch.Match m) -> !m.pair().related())
            .thenComparing(Comparator.comparingDouble(JoinSearch.Match::rate).reversed())
            .thenComparing(Comparator.comparingInt(JoinSearch.Match::sampled).reversed()));
    for (JoinSearch.Match m : ranked) {
      JoinPair p = m.pair();
      if (out.size() < MAX_OPTIONS && perTable.merge(p.lookup(), 1, Integer::sum) <= PER_TABLE) {
        TableMeta lookup = Objects.requireNonNull(byName.get(p.lookup()));
        boolean seen = level(draft, p.baseColumn()) <= scope.clearance();
        out.add(
            new JoinOption(
                p.lookup(),
                lookup.remarks(),
                p.baseColumn(),
                p.lookupColumn(),
                m.sampled(),
                m.matched(),
                m.rate(),
                seen ? m.examples() : List.of()));
      }
    }
    return new Found(out, search.unchecked() + all.size() - pairs.size());
  }

  private static List<TableMeta> lookups(
      List<TableMeta> tables, DatasetSpec draft, @Nullable String only, DataSourceType type) {
    Set<String> used = new HashSet<>();
    used.add(draft.base().table().toLowerCase(Locale.ROOT));
    draft.joins().forEach((JoinSpec j) -> used.add(j.table().toLowerCase(Locale.ROOT)));
    List<TableMeta> out = new ArrayList<>();
    for (TableMeta t : tables) {
      String name = t.name().toLowerCase(Locale.ROOT);
      boolean wanted = only == null ? !FACT.matcher(name).matches() : name.equalsIgnoreCase(only);
      // 不同库中的同名表只取第一张，与添加关联时的选择一致。
      if (wanted && SpecValidator.safeTable(t.name(), type) && used.add(name)) {
        out.add(t);
      }
    }
    out.sort(
        Comparator.comparing((TableMeta t) -> !DIM.matcher(t.name()).matches())
            .thenComparing(TableMeta::name));
    return out;
  }

  /** Pairs worth comparing: the same kind of value, not personal data, likely keys first. */
  static List<JoinPair> pairs(DatasetSpec draft, List<TableMeta> lookups, DataSourceType type) {
    List<JoinPair> likely = new ArrayList<>();
    List<JoinPair> rest = new ArrayList<>();
    for (TableMeta t : lookups) {
      for (TableMeta.Column c : t.columns()) {
        ColumnKind kind = ColumnKind.of(c.dataType());
        String column = FieldInference.usableColumn(c.name(), type).orElse(null);
        if (column == null
            || !joinable(kind)
            || NOTES.matcher(column).matches()
            || FieldInference.privacy(column, c.remarks()) >= FieldInference.PERSONAL) {
          continue;
        }
        for (FieldSpec f : draft.fields()) {
          boolean related = related(f.column(), t.name(), column);
          if (f.calculated()
              || !f.alias().equals(draft.base().alias())
              || ColumnKind.of(f.dataType()) != kind
              || level(f) >= FieldInference.PERSONAL
              || (f.role() == SemanticType.MEASURE && !related)) {
            continue;
          }
          JoinPair p = new JoinPair(t.name(), f.column(), column, related);
          (related || c.primaryKey() ? likely : rest).add(p);
        }
      }
    }
    likely.addAll(rest);
    return likely;
  }

  private static boolean joinable(ColumnKind kind) {
    return kind == ColumnKind.TEXT || kind == ColumnKind.INTEGER;
  }

  /** Whether the names share a word that says what the column identifies. */
  static boolean related(String baseColumn, String table, String lookupColumn) {
    Set<String> words = words(table);
    words.addAll(words(lookupColumn));
    return words(baseColumn).stream().anyMatch(words::contains);
  }

  private static Set<String> words(String name) {
    Set<String> out = new HashSet<>(List.of(name.toLowerCase(Locale.ROOT).split("_")));
    out.removeIf(w -> w.isBlank() || GENERIC.contains(w));
    return out;
  }

  private static int level(DatasetSpec draft, String column) {
    return draft.fields().stream()
        .filter(f -> !f.calculated() && f.alias().equals(draft.base().alias()))
        .filter(f -> f.column().equals(column))
        .mapToInt(JoinFinder::level)
        .max()
        .orElse(0);
  }

  private static int level(FieldSpec f) {
    return Math.max(f.sensitivity(), FieldInference.privacy(f.column(), f.name()));
  }
}

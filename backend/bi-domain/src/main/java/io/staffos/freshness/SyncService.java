package io.staffos.freshness;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.SyncSummary;
import io.staffos.datasource.TableMeta;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Daily metadata sync of data sources, and a check of what a sync breaks: published datasets whose
 * tables or columns are gone. The people responsible are told once a day per dataset.
 */
public final class SyncService {
  private static final Pattern COLUMN_REF =
      Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*\\.\\s*([A-Za-z_][A-Za-z0-9_]*)");
  private static final LocalTime DEFAULT_AT = LocalTime.of(3, 0);

  private final DataSourceService sources;
  private final SemanticRepository semantics;
  private final FreshnessStore store;
  private final FreshnessNotifier notifier;
  private final Clock clock;
  private final ZoneId zone;

  public SyncService(
      DataSourceService sources,
      SemanticRepository semantics,
      FreshnessStore store,
      FreshnessNotifier notifier,
      Clock clock,
      ZoneId zone) {
    this.sources = sources;
    this.semantics = semantics;
    this.store = store;
    this.notifier = notifier;
    this.clock = clock;
    this.zone = zone;
  }

  /**
   * A data source's sync schedule as shown on its page.
   *
   * @param dataSource data source key
   * @param available the source can be synced on a schedule (built-in sources cannot)
   * @param enabled runs every day
   * @param time time of day, HH:MM
   * @param next next run, when enabled
   * @param lastRun last run
   * @param lastResult what it found or why it failed
   * @param lastOk the last run succeeded
   */
  public record SyncScheduleView(
      String dataSource,
      boolean available,
      boolean enabled,
      String time,
      @Nullable Instant next,
      @Nullable Instant lastRun,
      @Nullable String lastResult,
      boolean lastOk) {}

  public SyncScheduleView schedule(String tenant, String key) {
    DataSourceRecord r = sources.get(tenant, key);
    return view(r, store.schedule(tenant, key).orElse(null));
  }

  /** Turns the daily sync on or off and sets its time. */
  public SyncScheduleView save(
      String tenant, String user, String key, boolean enabled, @Nullable String time) {
    DataSourceRecord r = sources.get(tenant, key);
    if (r.builtIn()) {
      throw new BiException(ErrorCode.CONFLICT, "内置数据源由部署配置管理，不提供定时同步");
    }
    LocalTime at = time(time);
    Optional<SyncSchedule> old = store.schedule(tenant, key);
    SyncSchedule s =
        new SyncSchedule(
            tenant,
            key,
            enabled,
            at,
            old.map(SyncSchedule::lastRun).orElse(null),
            old.map(SyncSchedule::lastResult).orElse(null),
            old.map(SyncSchedule::lastOk).orElse(false),
            user,
            clock.instant());
    store.saveSchedule(s);
    return view(r, s);
  }

  /** Runs the syncs that are due; returns how many ran. Called every minute. */
  public int tick() {
    Instant now = clock.instant();
    int ran = 0;
    for (SyncSchedule s : store.schedules()) {
      Instant due = due(s);
      if (!s.enabled() || due == null || due.isAfter(now)) {
        continue;
      }
      run(s, now);
      ran++;
    }
    return ran;
  }

  /** What in a dataset the synced tables no longer have, one line each. */
  static List<String> problems(Dataset ds, List<TableMeta> tables) {
    Map<String, TableMeta> byName = new LinkedHashMap<>();
    for (TableMeta t : tables) {
      byName.put(t.qualifiedName().toLowerCase(Locale.ROOT), t);
      byName.putIfAbsent(t.name().toLowerCase(Locale.ROOT), t);
    }
    Map<String, String> aliases = new LinkedHashMap<>();
    if (!ds.customSql()) {
      aliases.put(ds.baseAlias(), ds.baseTable());
    }
    for (Dataset.Join j : ds.joins()) {
      aliases.put(j.alias(), j.table());
    }
    List<String> out = new ArrayList<>();
    Set<String> missingTables = new TreeSet<>();
    for (String table : aliases.values()) {
      if (!byName.containsKey(table.toLowerCase(Locale.ROOT))) {
        missingTables.add(table);
        out.add("表 " + table + " 不存在");
      }
    }
    Map<String, String> refs = new LinkedHashMap<>();
    for (DatasetField f : ds.fields()) {
      collect(f.expr(), label(f), refs);
    }
    for (Dataset.Join j : ds.joins()) {
      collect(j.on(), "关联条件", refs);
    }
    for (Map.Entry<String, String> e : refs.entrySet()) {
      String[] ref = e.getKey().split("\\.", 2);
      String table = aliases.get(ref[0]);
      if (table == null || missingTables.contains(table)) {
        continue;
      }
      TableMeta t = byName.get(table.toLowerCase(Locale.ROOT));
      boolean present =
          t != null && t.columns().stream().anyMatch(c -> c.name().equalsIgnoreCase(ref[1]));
      if (!present) {
        out.add("表 " + table + " 缺少列 " + ref[1] + "（" + e.getValue() + "）");
      }
    }
    return out;
  }

  // ------------------------------------------------------------------ internals

  private void run(SyncSchedule s, Instant now) {
    DataSourceRecord r;
    try {
      r = sources.get(s.tenant(), s.dataSource());
    } catch (BiException e) {
      store.saveSchedule(s.ran(now, "数据源不存在", false));
      return;
    }
    SyncSummary summary;
    try {
      summary = sources.sync(s.tenant(), s.dataSource());
    } catch (BiException e) {
      store.saveSchedule(s.ran(now, String.valueOf(e.getMessage()), false));
      return;
    }
    List<TableMeta> tables = sources.tables(s.tenant(), s.dataSource());
    int affected = 0;
    LocalDate today = LocalDate.ofInstant(now, zone);
    for (Dataset ds : semantics.current().datasets()) {
      if (!ds.dataSource().equals(s.dataSource())) {
        continue;
      }
      List<String> problems = problems(ds, tables);
      if (problems.isEmpty()) {
        continue;
      }
      affected++;
      if (store.claimNotice(s.tenant(), ds.key(), today, now)) {
        notifier.structureChanged(s.tenant(), r.key(), r.name(), ds, problems);
      }
    }
    String result =
        "新增 "
            + summary.added()
            + " 张、删除 "
            + summary.removed()
            + " 张、变更 "
            + summary.changed()
            + " 张"
            + (affected == 0 ? "" : "；影响 " + affected + " 个已发布数据集");
    store.saveSchedule(s.ran(now, result, true));
  }

  private SyncScheduleView view(DataSourceRecord r, @Nullable SyncSchedule s) {
    if (s == null) {
      return new SyncScheduleView(
          r.key(), !r.builtIn(), false, DEFAULT_AT.toString(), null, null, null, false);
    }
    return new SyncScheduleView(
        r.key(),
        !r.builtIn(),
        s.enabled(),
        s.at().toString(),
        s.enabled() ? due(s) : null,
        s.lastRun(),
        s.lastResult(),
        s.lastOk());
  }

  /** The first time of day after both the last run and the last change of the schedule. */
  private @Nullable Instant due(SyncSchedule s) {
    Instant last = s.lastRun();
    Instant from = last == null || last.isBefore(s.updatedAt()) ? s.updatedAt() : last;
    ZonedDateTime f = from.atZone(zone);
    ZonedDateTime candidate = f.toLocalDate().atTime(s.at()).atZone(zone);
    if (!candidate.isAfter(f)) {
      candidate = candidate.plusDays(1);
    }
    return candidate.toInstant();
  }

  private static LocalTime time(@Nullable String text) {
    if (text == null || text.isBlank()) {
      return DEFAULT_AT;
    }
    try {
      return LocalTime.parse(text.trim());
    } catch (DateTimeParseException e) {
      throw new BiException(ErrorCode.INVALID_REQUEST, "同步时间应为 HH:MM，例如 03:00");
    }
  }

  private static void collect(String expr, String label, Map<String, String> refs) {
    Matcher m = COLUMN_REF.matcher(expr);
    while (m.find()) {
      refs.putIfAbsent(m.group(1) + "." + m.group(2), label);
    }
  }

  private static String label(DatasetField f) {
    String d = f.description();
    return "字段 " + (d == null || d.isBlank() ? f.key() : d);
  }
}

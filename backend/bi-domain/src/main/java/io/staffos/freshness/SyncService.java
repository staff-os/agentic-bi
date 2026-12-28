package io.staffos.freshness;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.SyncSummary;
import io.staffos.datasource.TableChange;
import io.staffos.datasource.TableMeta;
import io.staffos.freshness.SyncRun.Affected;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Metadata sync of data sources, in the background when started by hand or on a schedule, and a
 * check of what a sync breaks: published datasets whose tables or columns are gone or have another
 * type. The people responsible are told once a day per dataset about what is gone, and right away
 * about a changed type. A source has at most one sync running, on any node.
 */
public final class SyncService {
    private static final Pattern COLUMN_REF =
            Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*\\.\\s*([A-Za-z_][A-Za-z0-9_]*)");
    private static final LocalTime DEFAULT_AT = LocalTime.of(3, 0);

    /** A run older than this died with its server. */
    private static final Duration STALE = Duration.ofMinutes(30);

    private static final String SCHEDULER = "system";
    private static final System.Logger LOG = System.getLogger(SyncService.class.getName());

    private final DataSourceService sources;
    private final SemanticRepository semantics;
    private final FreshnessStore store;
    private final FreshnessNotifier notifier;
    private final Clock clock;
    private final ZoneId zone;
    private final Executor executor;

    public SyncService(
            DataSourceService sources,
            SemanticRepository semantics,
            FreshnessStore store,
            FreshnessNotifier notifier,
            Clock clock,
            ZoneId zone,
            Executor executor) {
        this.sources = sources;
        this.semantics = semantics;
        this.store = store;
        this.notifier = notifier;
        this.clock = clock;
        this.zone = zone;
        this.executor = executor;
    }

    /**
     * A data source's sync schedule as shown on its page.
     *
     * @param dataSource data source key
     * @param available the source can be synced on a schedule (built-in sources cannot)
     * @param enabled runs on its schedule
     * @param time time of day, HH:MM; an hourly schedule keeps its minute and counts hours from it
     * @param frequency hourly, daily or weekly
     * @param everyHours hours between runs of an hourly schedule
     * @param weekday day of a weekly schedule, 1 (Monday) to 7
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
            SyncFrequency.Unit frequency,
            int everyHours,
            int weekday,
            @Nullable Instant next,
            @Nullable Instant lastRun,
            @Nullable String lastResult,
            boolean lastOk) {}

    /**
     * The latest sync of a data source.
     *
     * @param state {@code IDLE} when none ran yet, else running, succeeded or failed
     * @param automatic started by the schedule
     * @param startedBy who started it
     * @param startedAt when
     * @param finishedAt when it ended
     * @param message what it found, or why it failed
     * @param affected published datasets the found structure breaks or changes
     */
    public record SyncRunView(
            String state,
            boolean automatic,
            @Nullable String startedBy,
            @Nullable Instant startedAt,
            @Nullable Instant finishedAt,
            @Nullable String message,
            List<Affected> affected) {}

    /** Starts a sync in the background; returns the running one when there already is one. */
    public SyncRunView start(String tenant, String user, String key) {
        DataSourceRecord r = sources.get(tenant, key);
        SyncRun run = claim(key, false, user);
        if (run != null) {
            try {
                executor.execute(() -> perform(tenant, r, run));
            } catch (RejectedExecutionException e) {
                finish(tenant, run.failed(now(), "服务正在停止，请稍后重试"));
            }
        }
        return latest(tenant, key);
    }

    /** The state shown in both the catalog and the latest sync. */
    public enum SyncState {
        IDLE,
        RUNNING,
        OK,
        FAILED
    }

    private static SyncState state(SyncRun.State state, Instant startedAt, Instant staleBefore) {
        return switch (state) {
            case RUNNING -> startedAt.isBefore(staleBefore) ? SyncState.FAILED : SyncState.RUNNING;
            case FAILED -> SyncState.FAILED;
            case OK -> SyncState.OK;
        };
    }

    /** One read of the latest runs. Sources with no background sync are idle. */
    public Map<String, SyncState> latestStates(String tenant, @Nullable String key) {
        Instant staleBefore = now().minus(STALE);
        Map<String, SyncState> states = new LinkedHashMap<>();
        for (var run : store.syncProgress(tenant, key)) {
            states.put(run.key(), state(run.state(), run.startedAt(), staleBefore));
        }
        return states;
    }

    /** The latest sync, for a page waiting for it to end. */
    public SyncRunView latest(String tenant, String key) {
        sources.get(tenant, key);
        SyncRun run = store.syncRun(key).orElse(null);
        if (run == null) {
            return new SyncRunView(SyncState.IDLE.name(), false, null, null, null, null, List.of());
        }
        SyncState current = state(run.state(), run.startedAt(), now().minus(STALE));
        boolean lost = current == SyncState.FAILED && run.state() == SyncRun.State.RUNNING;
        List<Affected> visible =
                run.affected().stream()
                        .filter(a -> semantics.forTenant(tenant).dataset(a.dataset()).isPresent())
                        .toList();
        int others = run.affected().size() - visible.size();
        return new SyncRunView(
                current.name(),
                run.automatic(),
                run.startedBy(),
                run.startedAt(),
                run.finishedAt(),
                lost
                        ? "同步中断，请重新同步"
                        : others == 0
                                ? run.message()
                                : run.message() + "（其中 " + others + " 个属于其他租户）",
                visible);
    }

    public SyncScheduleView schedule(String tenant, String key) {
        DataSourceRecord r = sources.get(tenant, key);
        return view(r, store.schedule(tenant, key).orElse(null));
    }

    /** Turns the scheduled sync on or off and sets when it runs. */
    public SyncScheduleView save(
            String tenant,
            String user,
            String key,
            boolean enabled,
            @Nullable String time,
            SyncFrequency frequency) {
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
                        frequency,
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
            if (s.enabled() && !due(s).isAfter(now) && run(s, now)) {
                ran++;
            }
        }
        return ran;
    }

    /** What in a dataset the synced tables no longer have, one line each. */
    static List<String> problems(Dataset ds, List<TableMeta> tables) {
        return missing(ds, tables, false, Set.of());
    }

    // ------------------------------------------------------------------ internals

    /**
     * Tables and columns a dataset uses that are gone.
     *
     * @param truncated the sync did not read every table, so one that is not listed may exist
     * @param sqlColumns result columns of a SQL dataset's query; empty when unknown
     */
    private static List<String> missing(
            Dataset ds, List<TableMeta> tables, boolean truncated, Set<String> sqlColumns) {
        Map<String, TableMeta> byName = new LinkedHashMap<>();
        for (TableMeta t : tables) {
            byName.put(t.qualifiedName().toLowerCase(Locale.ROOT), t);
            byName.putIfAbsent(t.name().toLowerCase(Locale.ROOT), t);
        }
        Map<String, List<String>> aliases = aliases(ds);
        List<String> out = new ArrayList<>();
        Set<String> missingTables = new TreeSet<>();
        for (List<String> used : aliases.values()) {
            for (String table : used) {
                if (!byName.containsKey(table.toLowerCase(Locale.ROOT))
                        && missingTables.add(table)) {
                    if (!truncated) {
                        out.add("表 " + table + " 不存在");
                    }
                }
            }
        }
        for (Map.Entry<String, String> e : references(ds).entrySet()) {
            String[] ref = e.getKey().split("\\.", 2);
            if (ds.customSql() && ref[0].equals(ds.baseAlias())) {
                if (!sqlColumns.isEmpty()
                        && !sqlColumns.contains(ref[1].toLowerCase(Locale.ROOT))) {
                    out.add("自定义 SQL 的结果缺少列 " + ref[1] + "（" + e.getValue() + "）");
                }
                continue;
            }
            for (String table : aliases.getOrDefault(ref[0], List.of())) {
                if (missingTables.contains(table)) {
                    continue;
                }
                TableMeta t = byName.get(table.toLowerCase(Locale.ROOT));
                boolean present =
                        t != null
                                && t.columns().stream()
                                        .anyMatch(c -> c.name().equalsIgnoreCase(ref[1]));
                if (!present) {
                    out.add("表 " + table + " 缺少列 " + ref[1] + "（" + e.getValue() + "）");
                }
            }
        }
        return out;
    }

    /** Columns a dataset uses whose type is another one since the previous sync. */
    static List<String> retyped(Dataset ds, List<TableChange> changes) {
        Map<String, List<String>> aliases = aliases(ds);
        Map<String, String> refs = references(ds);
        String sql = ds.customSql() ? String.valueOf(ds.baseSql()) : "";
        List<String> out = new ArrayList<>();
        for (TableChange change : changes) {
            for (TableChange.ColumnChange c : change.columns()) {
                if (c.kind() != TableChange.Kind.CHANGED || type(c.from()).equals(type(c.to()))) {
                    continue;
                }
                String text = " 列 " + c.name() + " 的类型由 " + type(c.from()) + " 变为 " + type(c.to());
                if (mentions(sql, unqualified(change.table())) && mentions(sql, c.name())) {
                    out.add("自定义 SQL 引用的表 " + unqualified(change.table()) + text);
                }
                for (Map.Entry<String, String> e : refs.entrySet()) {
                    String[] ref = e.getKey().split("\\.", 2);
                    if (!ref[1].equalsIgnoreCase(c.name())) {
                        continue;
                    }
                    aliases.getOrDefault(ref[0], List.of()).stream()
                            .filter(table ->
                                    table.equalsIgnoreCase(change.table())
                                            || table.equalsIgnoreCase(unqualified(change.table())))
                            .forEach(table ->
                                    out.add("表 " + table + text + "（" + e.getValue() + "）"));
                }
            }
        }
        return out;
    }

    /** Physical tables by the alias expressions use; a SQL dataset's base has none. */
    private static Map<String, List<String>> aliases(Dataset ds) {
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        if (!ds.customSql()) {
            aliases.put(ds.baseAlias(), ds.baseTables());
        }
        for (Dataset.Join j : ds.joins()) {
            aliases.put(j.alias(), List.of(j.table()));
        }
        return aliases;
    }

    /** {@code alias.column} references, each with the first field or join that uses it. */
    private static Map<String, String> references(Dataset ds) {
        Map<String, String> refs = new LinkedHashMap<>();
        for (DatasetField f : ds.fields()) {
            collect(f.expr(), label(f), refs);
        }
        for (Dataset.Join j : ds.joins()) {
            collect(j.on(), "关联条件", refs);
        }
        return refs;
    }

    private static String unqualified(String table) {
        return table.substring(table.lastIndexOf('.') + 1);
    }

    /** The type without length and nullability, which do not change how a field can be used. */
    private static String type(@Nullable String t) {
        return String.valueOf(t).replace(" NOT NULL", "").replaceAll("\\s*\\([^)]*\\)", "");
    }

    private static boolean mentions(String sql, String name) {
        return Pattern.compile(
                        "(?<![A-Za-z0-9_])" + Pattern.quote(name) + "(?![A-Za-z0-9_])",
                        Pattern.CASE_INSENSITIVE)
                .matcher(sql)
                .find();
    }

    /** Runs a due schedule; false when another sync of the source is running, to try again later. */
    private boolean run(SyncSchedule s, Instant now) {
        DataSourceRecord r;
        try {
            r = sources.get(s.tenant(), s.dataSource());
        } catch (BiException e) {
            store.saveSchedule(s.ran(now, "数据源不存在", false));
            return true;
        }
        SyncRun run = claim(r.key(), true, SCHEDULER);
        if (run == null) {
            return false;
        }
        SyncRun done = perform(s.tenant(), r, run);
        // The schedule may have been changed while the sync ran.
        SyncSchedule current = store.schedule(s.tenant(), s.dataSource()).orElse(s);
        store.saveSchedule(
                current.ran(now, String.valueOf(done.message()), done.state() == SyncRun.State.OK));
        return true;
    }

    private @Nullable SyncRun claim(String key, boolean automatic, String user) {
        Instant at = now();
        SyncRun run = SyncRun.start(key, automatic, user, at, store.syncRun(key).orElse(null));
        return store.claimSync(run, at.minus(STALE)) ? run : null;
    }

    private SyncRun perform(String tenant, DataSourceRecord r, SyncRun run) {
        SyncRun done;
        try {
            List<TableMeta> before = sources.tables(tenant, r.key());
            SyncSummary summary = sources.sync(tenant, r.key());
            List<Affected> affected = affected(tenant, r, before, summary);
            done = run.succeeded(now(), result(summary, affected.size()), affected);
        } catch (BiException e) {
            done = run.failed(now(), String.valueOf(e.getMessage()));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Metadata sync of " + r.key() + " failed", e);
            done = run.failed(now(), "同步失败：平台处理结果时出错，请查看服务日志");
        }
        finish(tenant, done);
        return done;
    }

    private void finish(String tenant, SyncRun done) {
        store.finishSync(done);
        try {
            notifier.syncFinished(tenant, done);
        } catch (RuntimeException e) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Could not report the sync of " + done.dataSource(),
                    e);
        }
    }

    /**
     * Checks every published dataset on the source and tells who looks after the broken ones. On a
     * shared source these can belong to several tenants; each is told about its own.
     */
    private List<Affected> affected(
            String tenant, DataSourceRecord r, List<TableMeta> before, SyncSummary summary) {
        List<TableMeta> tables = sources.tables(tenant, r.key());
        List<TableChange> changes =
                before.isEmpty() ? List.of() : TableChange.between(before, tables);
        Instant now = now();
        LocalDate today = LocalDate.ofInstant(now, zone);
        List<Affected> out = new ArrayList<>();
        for (Dataset ds : semantics.current().datasets()) {
            if (!ds.dataSource().equals(r.key())) {
                continue;
            }
            String owner = semantics.current().owner(Owned.DATASET, ds.key()).orElse(tenant);
            if (owner.equals(SemanticModel.NOBODY)) {
                continue;
            }
            List<String> problems = new ArrayList<>();
            Set<String> sqlColumns = Set.of();
            if (ds.customSql()) {
                var shape = sources.sqlShape(owner, r.key(), String.valueOf(ds.baseSql()));
                sqlColumns = shape.columns();
                if (shape.problem() != null) {
                    problems.add("自定义 SQL：" + shape.problem());
                }
            }
            problems.addAll(missing(ds, tables, summary.truncated(), sqlColumns));
            List<String> retyped = retyped(ds, changes);
            problems.addAll(retyped);
            if (problems.isEmpty()) {
                continue;
            }
            out.add(new Affected(ds.key(), ds.name(), problems));
            // What is gone stays gone until someone acts, so it is repeated daily. A changed type
            // is
            // only seen by this sync and must not be lost to an earlier notice of the same day.
            boolean first = store.claimNotice(owner, ds.key(), today, now);
            if (first || !retyped.isEmpty()) {
                notifier.structureChanged(owner, r.key(), r.name(), ds, problems);
            }
        }
        return out;
    }

    private static String result(SyncSummary summary, int affected) {
        return "新增 "
                + summary.added()
                + " 张、删除 "
                + summary.removed()
                + " 张、变更 "
                + summary.changed()
                + " 张"
                + (affected == 0 ? "" : "；影响 " + affected + " 个已发布数据集");
    }

    /** As precise as the database stores it, so a run read back equals the one saved. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private SyncScheduleView view(DataSourceRecord r, @Nullable SyncSchedule s) {
        if (s == null) {
            return new SyncScheduleView(
                    r.key(),
                    !r.builtIn(),
                    false,
                    DEFAULT_AT.toString(),
                    SyncFrequency.DAILY.unit(),
                    SyncFrequency.DAILY.everyHours(),
                    SyncFrequency.DAILY.weekday().getValue(),
                    null,
                    null,
                    null,
                    false);
        }
        return new SyncScheduleView(
                r.key(),
                !r.builtIn(),
                s.enabled(),
                s.at().toString(),
                s.frequency().unit(),
                s.frequency().everyHours(),
                s.frequency().weekday().getValue(),
                s.enabled() ? due(s) : null,
                s.lastRun(),
                s.lastResult(),
                s.lastOk());
    }

    /** The first due time after both the last run and the last change of the schedule. */
    private Instant due(SyncSchedule s) {
        Instant last = s.lastRun();
        Instant from = last == null || last.isBefore(s.updatedAt()) ? s.updatedAt() : last;
        return s.frequency().next(from, s.at(), zone);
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

package io.staffos.freshness;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.compile.Dialect;
import io.staffos.query.exec.DataVersions;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.result.DataFreshness;
import io.staffos.query.result.FreshnessLookup;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Probes published datasets for their latest date, judges them against their declared update time,
 * and serves that to results (freshness), the result cache (data versions) and scheduled sends
 * (readiness).
 */
public final class FreshnessService implements FreshnessLookup, DataVersions {
    /** Repeated update notifications within this window are handled once. */
    static final Duration NOTIFY_WINDOW = Duration.ofSeconds(10);

    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("MM-dd");
    private static final System.Logger LOG = System.getLogger(FreshnessService.class.getName());

    private final SemanticRepository semantics;
    private final QueryExecutor executor;
    private final FreshnessStore store;
    private final Clock clock;
    private final ZoneId zone;
    private final Duration interval;

    /**
     * @param interval how often a dataset is probed at most while it is not late
     */
    public FreshnessService(
            SemanticRepository semantics,
            QueryExecutor executor,
            FreshnessStore store,
            Clock clock,
            ZoneId zone,
            Duration interval) {
        this.semantics = semantics;
        this.executor = executor;
        this.store = store;
        this.clock = clock;
        this.zone = zone;
        this.interval = interval;
    }

    /**
     * One dataset's freshness, as shown on its page and in lists.
     *
     * @param dataset dataset key
     * @param name display name
     * @param dataSource data source key
     * @param rule declared update time, e.g. T+1 06:00; empty when not declared
     * @param ruleText the rule in words; null when not declared
     * @param probeable the dataset has a time field on its base table
     * @param latest latest date found
     * @param expected latest date the rule asks for now; null when not declared
     * @param status status
     * @param statusLabel status in words
     * @param note why it is late or unknown; null otherwise
     * @param checkedAt last successful probe
     * @param changedAt when the data last changed (new latest date or update notification)
     * @param notifiedAt last update notification
     * @param latestAt latest hour found; null unless the rule is hourly
     * @param expectedAt latest hour the rule asks for now; null unless the rule is hourly
     */
    public record DatasetFreshness(
            String dataset,
            String name,
            String dataSource,
            String rule,
            @Nullable String ruleText,
            boolean probeable,
            @Nullable LocalDate latest,
            @Nullable LocalDate expected,
            FreshnessStatus status,
            String statusLabel,
            @Nullable String note,
            @Nullable Instant checkedAt,
            @Nullable Instant changedAt,
            @Nullable Instant notifiedAt,
            @Nullable LocalDateTime latestAt,
            @Nullable LocalDateTime expectedAt) {

        private String latestText() {
            return latestAt == null ? day(latest) : HOUR.format(latestAt);
        }

        private String expectedText() {
            return expectedAt == null ? day(expected) : HOUR.format(expectedAt);
        }
    }

    /**
     * Whether the data a send needs is there.
     *
     * @param ready all datasets are ready
     * @param reason what is missing, for the run record; empty when ready
     * @param latest the earliest latest date among the datasets, for the message footer
     */
    public record Readiness(boolean ready, String reason, @Nullable LocalDate latest) {}

    /** The published datasets a tenant may know, by name. */
    public List<DatasetFreshness> list(String tenant) {
        var states = new java.util.HashMap<String, FreshnessState>();
        for (var s : store.states()) {
            states.put(s.dataset(), s);
        }
        return semantics.forTenant(tenant).datasets().stream()
                .sorted(Comparator.comparing(Dataset::name))
                .map(ds ->
                        view(
                                ds,
                                states.getOrDefault(
                                        ds.key(),
                                        FreshnessState.initial(ds.key(), ds.dataSource()))))
                .toList();
    }

    public DatasetFreshness get(String tenant, String key) {
        return view(dataset(tenant, key));
    }

    /** Probes a dataset now. */
    public DatasetFreshness check(String tenant, String key) {
        Dataset ds = dataset(tenant, key);
        probe(ds);
        return view(ds);
    }

    /**
     * An update notification from the data pipeline: probes now and invalidates cached results even
     * when the latest date did not change (a backfill). Repeats within {@link #NOTIFY_WINDOW} are
     * ignored.
     */
    public DatasetFreshness updated(String tenant, String key) {
        return updated(dataset(tenant, key));
    }

    /** The same for a dataset whose source the platform itself refreshed. */
    public DatasetFreshness updated(Dataset ds) {
        Instant now = clock.instant();
        FreshnessState s = state(ds);
        Instant last = s.notifiedAt();
        if (last != null && Duration.between(last, now).compareTo(NOTIFY_WINDOW) < 0) {
            return view(ds);
        }
        store.save(s.notified(now));
        probe(ds);
        store.bump(ds.dataSource());
        return view(ds);
    }

    /** Probes the datasets that are due; returns how many were probed. Called every minute. */
    public int tick() {
        Instant now = clock.instant();
        int probed = 0;
        for (Dataset ds : semantics.current().datasets()) {
            if (!FreshnessProbe.probeable(ds)) {
                continue;
            }
            FreshnessState s = state(ds);
            Instant attempted = s.attemptedAt();
            boolean due =
                    attempted == null
                            || Duration.between(attempted, now).compareTo(interval) >= 0
                            || status(ds, s) == FreshnessStatus.LATE
                            || hourMissing(ds, s);
            if (due) {
                probe(ds);
                probed++;
            }
        }
        return probed;
    }

    /**
     * Whether the datasets have what a send needs: none is late, and each declared one reaches {@code
     * through} when given. Datasets without a declared update time or whose state is unknown count as
     * ready, so a send never waits on missing information.
     */
    public Readiness ready(List<String> datasets, @Nullable LocalDate through) {
        List<String> missing = new ArrayList<>();
        LocalDate earliest = null;
        for (String key : datasets) {
            Optional<Dataset> found = semantics.current().dataset(key);
            if (found.isEmpty()) {
                continue;
            }
            DatasetFreshness f = view(found.get());
            LocalDate latest = f.latest();
            if (latest != null && (earliest == null || latest.isBefore(earliest))) {
                earliest = latest;
            }
            if (f.status() == FreshnessStatus.LATE) {
                missing.add(f.name() + " 截至 " + f.latestText() + "，应为 " + f.expectedText());
            } else if (f.status() == FreshnessStatus.FRESH && through != null) {
                String until = missingUntil(found.get(), f, through);
                if (until != null) {
                    missing.add(f.name() + " 截至 " + f.latestText() + "，本次需要到 " + until);
                }
            }
        }
        return new Readiness(missing.isEmpty(), String.join("；", missing), earliest);
    }

    /** What a send needs beyond the data there is; null when it reaches the end of the day. */
    private static @Nullable String missingUntil(
            Dataset ds, DatasetFreshness f, LocalDate through) {
        LocalDateTime end = FreshnessProbe.rule(ds).map(r -> r.endOf(through)).orElse(null);
        LocalDateTime hour = f.latestAt();
        if (end != null && hour != null) {
            return hour.isBefore(end) ? HOUR.format(end) : null;
        }
        LocalDate latest = f.latest();
        return latest != null && latest.isBefore(through) ? day(through) : null;
    }

    @Override
    public List<DataFreshness> of(String tenant, List<String> datasets) {
        List<DataFreshness> out = new ArrayList<>();
        for (String key : datasets) {
            semantics
                    .forTenant(tenant)
                    .dataset(key)
                    .map(this::view)
                    .ifPresent(f ->
                            out.add(
                                    new DataFreshness(
                                            f.dataset(),
                                            f.name(),
                                            f.latest(),
                                            f.status().name(),
                                            f.note(),
                                            f.latestAt())));
        }
        return out;
    }

    /**
     * The data source's version: bumped when a probe finds a new latest date or an update is
     * notified. Before the first bump the hour stands in, which bounds how stale a cached result can
     * get when nothing is known.
     */
    @Override
    public String version(String dataSource) {
        return versionToken(store.version(dataSource), clock.instant());
    }

    /** 为批量读取的版本生成与查询缓存一致的标记。 */
    public static String versionToken(long v, Instant now) {
        return v == 0 ? "h" + now.toEpochMilli() / 3_600_000L : "v" + v;
    }

    // ------------------------------------------------------------------ internals

    private Dataset dataset(String tenant, String key) {
        return semantics
                .forTenant(tenant)
                .dataset(key)
                .orElseThrow(
                        () -> new BiException(ErrorCode.NOT_FOUND, "数据集 " + key + " 不存在或尚未发布"));
    }

    private FreshnessState state(Dataset ds) {
        return store.find(ds.key())
                .orElseGet(() -> FreshnessState.initial(ds.key(), ds.dataSource()));
    }

    private void probe(Dataset ds) {
        var source = semantics.current().dataSource(ds.dataSource()).orElseThrow();
        var sql = FreshnessProbe.sql(ds, Dialect.of(source.dialect()));
        FreshnessState s = state(ds);
        Instant now = clock.instant();
        if (sql.isEmpty()) {
            return;
        }
        FreshnessState next;
        try {
            Object value = FreshnessProbe.latest(executor, ds, sql.get());
            LocalDateTime hour = hourly(ds) ? FreshnessProbe.toHour(value, zone) : null;
            LocalDate latest =
                    hour == null ? FreshnessProbe.toDate(value, zone) : hour.toLocalDate();
            next = s.probed(latest, hour, now);
            if (s.checkedAt() != null && s.differs(latest, hour)) {
                store.bump(ds.dataSource());
            }
        } catch (RuntimeException e) {
            String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Freshness probe of {0} failed: {1}",
                    ds.key(),
                    why);
            next = s.failed(why.length() > 500 ? why.substring(0, 500) : why, now);
        }
        store.save(next);
    }

    private DatasetFreshness view(Dataset ds) {
        return view(ds, state(ds));
    }

    private DatasetFreshness view(Dataset ds, FreshnessState s) {
        boolean probeable = FreshnessProbe.probeable(ds);
        Optional<FreshnessRule> rule = FreshnessProbe.rule(ds);
        LocalDate expected = rule.map(r -> r.expected(now())).orElse(null);
        boolean hourly = hourly(ds);
        FreshnessStatus status = status(ds, s);
        return new DatasetFreshness(
                ds.key(),
                ds.name(),
                ds.dataSource(),
                rule.map(FreshnessRule::text).orElse(""),
                rule.map(FreshnessRule::describe).orElse(null),
                probeable,
                s.latest(),
                expected,
                status,
                status.label(),
                note(ds, s, status, rule.orElse(null), expected),
                s.checkedAt(),
                s.changedAt(),
                s.notifiedAt(),
                hourly ? s.latestAt() : null,
                rule.map(r -> r.expectedAt(now())).orElse(null));
    }

    private FreshnessStatus status(Dataset ds, FreshnessState s) {
        Optional<FreshnessRule> rule = FreshnessProbe.rule(ds);
        if (rule.isEmpty() || !FreshnessProbe.probeable(ds)) {
            return FreshnessStatus.UNDECLARED;
        }
        if (s.unknown() || hourMissing(ds, s)) {
            return FreshnessStatus.UNKNOWN;
        }
        LocalDateTime due = rule.get().expectedAt(now());
        LocalDateTime hour = s.latestAt();
        if (due != null) {
            return hour == null || hour.isBefore(due)
                    ? FreshnessStatus.LATE
                    : FreshnessStatus.FRESH;
        }
        LocalDate latest = s.latest();
        LocalDate expected = rule.get().expected(now());
        return latest == null || latest.isBefore(expected)
                ? FreshnessStatus.LATE
                : FreshnessStatus.FRESH;
    }

    private @Nullable String note(
            Dataset ds,
            FreshnessState s,
            FreshnessStatus status,
            @Nullable FreshnessRule rule,
            @Nullable LocalDate expected) {
        return switch (status) {
            case LATE -> {
                if (rule == null || expected == null) {
                    yield null;
                }
                LocalDateTime hour = rule.expectedAt(now());
                if (hour != null) {
                    LocalDateTime latest = s.latestAt();
                    yield ds.name()
                            + "应包含 "
                            + HOUR.format(hour)
                            + " 的数据，目前"
                            + (latest == null ? "没有数据" : "截至 " + HOUR.format(latest));
                }
                LocalDate dueDay = expected.plusDays(rule.lagDays());
                yield ds.name()
                        + "应于 "
                        + day(dueDay)
                        + " "
                        + rule.readyAt()
                        + " 前更新至 "
                        + day(expected)
                        + "，目前"
                        + (s.latest() == null ? "没有数据" : "截至 " + day(s.latest()));
            }
            case UNKNOWN ->
                    s.failures() == 0 ? "尚未检查数据更新" : "最近 " + s.failures() + " 次检查失败：" + s.error();
            case FRESH, UNDECLARED -> null;
        };
    }

    private static boolean hourly(Dataset ds) {
        return FreshnessProbe.rule(ds).filter(r -> r.hours() != null).isPresent();
    }

    /** An hourly rule was published after the last probe, which only kept the date. */
    private static boolean hourMissing(Dataset ds, FreshnessState s) {
        return hourly(ds) && s.latest() != null && s.latestAt() == null;
    }

    private ZonedDateTime now() {
        return clock.instant().atZone(zone);
    }

    private static String day(@Nullable LocalDate d) {
        return d == null ? "无数据" : SHORT.format(d);
    }
}

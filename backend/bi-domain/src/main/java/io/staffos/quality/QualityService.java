package io.staffos.quality;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.freshness.FreshnessRule;
import io.staffos.freshness.FreshnessService;
import io.staffos.freshness.FreshnessService.DatasetFreshness;
import io.staffos.quality.QualityResult.Finding;
import io.staffos.quality.QualityResult.Outcome;
import io.staffos.query.compile.Dialect;
import io.staffos.query.compile.ProfileSql;
import io.staffos.query.compile.ProfileSql.Statement;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.exec.RowSet;
import io.staffos.query.result.QualityLookup;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Checks published datasets for missing values, repeated keys and unusual row counts, on the latest
 * complete day the freshness probe found. Each tenant sets its own rules, also for shared datasets.
 */
public final class QualityService {
    /** Days a day's rows are compared with. */
    static final int HISTORY = 7;

    /** Of those, how many need data before the comparison means anything. */
    static final int MIN_HISTORY = 3;

    /** How soon a check that failed or broke runs again on its own. */
    static final Duration RETRY = Duration.ofHours(1);

    /** How often a dataset whose data has no day is checked. */
    static final Duration UNDATED = Duration.ofDays(1);

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final System.Logger LOG = System.getLogger(QualityService.class.getName());

    private final SemanticRepository semantics;
    private final FreshnessService freshness;
    private final QueryExecutor executor;
    private final QualityStore store;
    private final QualityNotifier notifier;
    private final Clock clock;
    private final ZoneId zone;

    public QualityService(
            SemanticRepository semantics,
            FreshnessService freshness,
            QueryExecutor executor,
            QualityStore store,
            QualityNotifier notifier,
            Clock clock,
            ZoneId zone) {
        this.semantics = semantics;
        this.freshness = freshness;
        this.executor = executor;
        this.store = store;
        this.notifier = notifier;
        this.clock = clock;
        this.zone = zone;
    }

    /** A field a rule can name. */
    public record QualityField(String key, String name) {}

    /**
     * A dataset's rule and latest result.
     *
     * @param dated rows can be told apart by day, which comparing row counts needs
     * @param fields fields of the base table that can be checked
     */
    public record DatasetQuality(
            String dataset,
            QualityRule rule,
            boolean dated,
            List<QualityField> fields,
            @Nullable QualityResult result,
            long ruleRev,
            long appliedSeq) {}

    /** Latest outcome and the number of checks that failed in this run. */
    public record QualitySummary(String dataset, int failing, Instant checkedAt, Outcome outcome) {}

    public DatasetQuality get(Scope scope, String key) {
        return view(scope, dataset(scope.tenant(), key));
    }

    /** The tenant's datasets that have a result. */
    public List<QualitySummary> list(String tenant) {
        SemanticModel model = semantics.forTenant(tenant);
        List<QualitySummary> out = new ArrayList<>();
        for (QualityStore.Entry e : store.list(tenant)) {
            Dataset ds = model.dataset(e.dataset()).orElse(null);
            if (ds == null || !e.rule().enabled()) {
                continue;
            }
            QualityResult r = currentResult(e, ds);
            if (r != null) {
                // On error, r.failing() retains previous failures for notification deduplication.
                Outcome outcome = r.outcome(e.rule());
                int failing =
                        outcome == Outcome.FAIL
                                ? (int)
                                        r.findings().stream()
                                                .filter(f -> f.outcome() == Outcome.FAIL)
                                                .count()
                                : 0;
                out.add(new QualitySummary(e.dataset(), failing, r.checkedAt(), outcome));
            }
        }
        return out;
    }

    /** Sets a dataset's rule and checks it at once when it is enabled. */
    public DatasetQuality save(Scope scope, String key, QualityRule rule) {
        Dataset ds = dataset(scope.tenant(), key);
        validate(scope, ds, rule);
        var entry =
                new QualityStore.Entry(
                        scope.tenant(),
                        key,
                        rule,
                        scope.userId(),
                        clock.instant(),
                        null,
                        0,
                        0,
                        null);
        entry = store.save(entry);
        if (rule.enabled()) {
            run(entry, ds);
        }
        return view(scope, ds);
    }

    /** Checks a dataset now. */
    public DatasetQuality check(Scope scope, String key) {
        Dataset ds = dataset(scope.tenant(), key);
        QualityStore.Entry entry =
                store.find(scope.tenant(), key)
                        .filter(e -> !e.rule().checksNothing())
                        .orElseThrow(() -> new BiException(ErrorCode.INVALID_REQUEST, "请先设置检查项"));
        run(entry, ds);
        return view(scope, ds);
    }

    /** Checks the datasets that are due; returns how many. Called every minute. */
    public int tick() {
        store.maintain(clock.instant());
        int checked = 0;
        for (QualityStore.Entry entry : store.enabled()) {
            Optional<Dataset> ds = semantics.forTenant(entry.tenant()).dataset(entry.dataset());
            if (ds.isPresent() && due(entry, ds.get())) {
                run(entry, ds.get());
                checked++;
            }
        }
        return checked;
    }

    // ------------------------------------------------------------------ internals

    private Dataset dataset(String tenant, String key) {
        return semantics
                .forTenant(tenant)
                .dataset(key)
                .orElseThrow(
                        () -> new BiException(ErrorCode.NOT_FOUND, "数据集 " + key + " 不存在或尚未发布"));
    }

    /** 同一标识下重新发布的模型只能使用当前绑定的检查结果。 */
    private static @Nullable QualityResult currentResult(QualityStore.Entry entry, Dataset ds) {
        QualityResult result = entry.result();
        return result != null && QualityLookup.binding(ds).equals(entry.appliedBinding())
                ? result
                : null;
    }

    private DatasetQuality view(Scope scope, Dataset ds) {
        Optional<QualityStore.Entry> entry = store.find(scope.tenant(), ds.key());
        return new DatasetQuality(
                ds.key(),
                entry.map(QualityStore.Entry::rule).orElse(QualityRule.NONE),
                time(ds) != null,
                ds.fields().stream()
                        .filter(f -> checkable(ds, f) && f.sensitivity() <= scope.clearance())
                        .map(f -> new QualityField(f.key(), name(f)))
                        .toList(),
                entry.map(e -> currentResult(e, ds)).orElse(null),
                entry.map(QualityStore.Entry::ruleRev).orElse(0L),
                entry.map(QualityStore.Entry::appliedSeq).orElse(0L));
    }

    private static void validate(Scope scope, Dataset ds, QualityRule rule) {
        if (rule.enabled() && rule.checksNothing()) {
            throw invalid("请至少设置一项检查");
        }
        if (rule.nulls().size() > QualityRule.MAX_FIELDS) {
            throw invalid("最多检查 " + QualityRule.MAX_FIELDS + " 个字段的空值率");
        }
        if (rule.keys().size() > QualityRule.MAX_KEYS) {
            throw invalid("主键最多由 " + QualityRule.MAX_KEYS + " 个字段组成");
        }
        List<String> fields = new ArrayList<>();
        for (QualityRule.NullLimit n : rule.nulls()) {
            if (n.maxPercent() < 0 || n.maxPercent() > 99) {
                throw invalid("空值率上限应为 0% 到 99%");
            }
            fields.add(n.field());
        }
        if (new HashSet<>(fields).size() < fields.size()
                || new HashSet<>(rule.keys()).size() < rule.keys().size()) {
            throw invalid("同一个字段只能选择一次");
        }
        fields.addAll(rule.keys());
        for (String key : fields) {
            if (ds.field(key)
                    .filter(f -> checkable(ds, f) && f.sensitivity() <= scope.clearance())
                    .isEmpty()) {
                throw invalid("字段 " + key + " 不存在、不在主表上或无权使用");
            }
        }
        Integer change = rule.rowChange();
        if (change != null) {
            if (change < 10 || change > 500) {
                throw invalid("行数变化幅度应为 10% 到 500%");
            }
            if (time(ds) == null) {
                throw invalid("主时间字段不在主表上，无法按天比较行数");
            }
        }
    }

    /** Why a check could not run, in words fit for users. Database errors are never passed on. */
    private static final class Unmeasurable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unmeasurable(String message) {
            super(message);
        }
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    /** Only fields of the base table: a lookup table does not add or drop rows of its own. */
    private static boolean checkable(Dataset ds, DatasetField f) {
        return !f.uses().isEmpty() && f.uses().stream().allMatch(ds.baseAlias()::equals);
    }

    private static @Nullable DatasetField time(Dataset ds) {
        String key = ds.timeField();
        return key == null ? null : ds.field(key).filter(f -> checkable(ds, f)).orElse(null);
    }

    private static String name(DatasetField f) {
        return f.description() == null || f.description().isBlank() ? f.key() : f.description();
    }

    private boolean due(QualityStore.Entry entry, Dataset ds) {
        DatasetFreshness state = freshness.get(entry.tenant(), ds.key());
        boolean dated = time(ds) != null;
        LocalDate day = dated ? day(ds, state) : null;
        if (dated && day == null) {
            // 还没有探测到数据日期。
            return false;
        }
        QualityResult last = currentResult(entry, ds);
        if (last == null) {
            return true;
        }
        Instant notified = state.notifiedAt();
        if (notified != null && notified.isAfter(last.checkedAt())) {
            return true;
        }
        Duration age = Duration.between(last.checkedAt(), clock.instant());
        if ((last.error() != null || !last.failing().isEmpty()) && age.compareTo(RETRY) >= 0) {
            return true;
        }
        return dated ? !day.equals(last.day()) : age.compareTo(UNDATED) >= 0;
    }

    /**
     * The latest day whose data is complete: today's is still growing, and so is yesterday's while an
     * hourly dataset has not reached its last hour.
     */
    private @Nullable LocalDate day(Dataset ds, DatasetFreshness state) {
        LocalDate latest = state.latest();
        if (latest == null) {
            return null;
        }
        LocalDate yesterday = LocalDate.ofInstant(clock.instant(), zone).minusDays(1);
        LocalDate day = latest.isAfter(yesterday) ? yesterday : latest;
        LocalDateTime hour = state.latestAt();
        if (hour != null) {
            LocalDateTime end =
                    FreshnessRule.parse(ds.freshnessSla()).map(r -> r.endOf(day)).orElse(null);
            return end != null && hour.isBefore(end) ? day.minusDays(1) : day;
        }
        return day;
    }

    private void run(QualityStore.Entry entry, Dataset ds) {
        String tenant = entry.tenant();
        boolean dated = time(ds) != null;
        DatasetFreshness state = freshness.get(tenant, ds.key());
        if (dated && state.latest() == null) {
            state = freshness.check(tenant, ds.key());
        }
        LocalDate day = dated ? day(ds, state) : null;
        String binding = QualityLookup.binding(ds);
        String epoch = freshness.version(ds.dataSource());
        QualityStore.Run run =
                store.begin(entry, binding, dated, day, state.notifiedAt(), clock.instant())
                        .orElse(null);
        if (run == null) {
            return;
        }
        QualityResult result;
        try {
            if (dated && day == null) {
                throw new Unmeasurable("没有读到数据日期，无法检查");
            }
            result = measure(entry.rule(), ds, tenant, day);
        } catch (RuntimeException e) {
            String why =
                    e instanceof Unmeasurable
                            ? String.valueOf(e.getMessage())
                            : "取数失败或超时，请确认检查的字段仍然存在";
            LOG.log(System.Logger.Level.WARNING, "数据质量检查未完成");
            result = new QualityResult(clock.instant(), day, 0, List.of(), List.of(), why);
        }
        boolean current =
                semantics.forTenant(tenant).dataset(ds.key()).filter(ds::equals).isPresent()
                        && epoch.equals(freshness.version(ds.dataSource()))
                        && Objects.equals(
                                state.notifiedAt(), freshness.get(tenant, ds.key()).notifiedAt());
        if (store.finish(run, result, current)) {
            notifier.failed(entry, ds, result);
        }
    }

    private QualityResult measure(
            QualityRule rule, Dataset ds, String tenant, @Nullable LocalDate day) {
        DatasetField time = time(ds);
        Dialect dialect =
                Dialect.of(
                        semantics
                                .forTenant(tenant)
                                .dataSource(ds.dataSource())
                                .orElseThrow()
                                .dialect());
        List<DatasetField> fields = rule.nulls().stream().map(n -> field(ds, n.field())).toList();
        Integer change = rule.rowChange();
        int history = day == null || change == null ? 0 : HISTORY;
        List<Long> counts =
                numbers(tenant, ds, ProfileSql.counts(ds, time, day, history, fields, dialect));
        long rows = counts.getFirst();
        List<Finding> findings = new ArrayList<>();
        if (change != null) {
            findings.add(rowCount(rows, counts.subList(1, 1 + history), change));
        }
        for (int i = 0; i < fields.size(); i++) {
            findings.add(
                    nulls(
                            fields.get(i),
                            counts.get(1 + history + i),
                            rows,
                            rule.nulls().get(i).maxPercent()));
        }
        if (!rule.keys().isEmpty()) {
            List<DatasetField> keys = rule.keys().stream().map(k -> field(ds, k)).toList();
            List<Long> found =
                    numbers(tenant, ds, ProfileSql.duplicates(ds, time, day, keys, dialect));
            findings.add(duplicates(keys, found.get(0), found.get(1), rows));
        }
        return new QualityResult(
                clock.instant(),
                day,
                rows,
                findings,
                findings.stream()
                        .filter(f -> f.outcome() == Outcome.FAIL)
                        .map(Finding::id)
                        .toList(),
                null);
    }

    private static DatasetField field(Dataset ds, String key) {
        return ds.field(key)
                .filter(f -> checkable(ds, f))
                .orElseThrow(() -> new Unmeasurable("字段 " + key + " 已不在数据集的主表上"));
    }

    private List<Long> numbers(String tenant, Dataset ds, Statement s) {
        RowSet rs =
                executor.scoped(
                        tenant,
                        io.staffos.query.exec.QueryScheduler.Kind.QUALITY,
                        ds.dataSource(),
                        s.sql(),
                        s.params(),
                        TIMEOUT,
                        1,
                        false);
        var row = rs.rows().getFirst();
        // 没有匹配的行时 SUM 返回空。
        return rs.columns().stream()
                .map(c -> row.get(c) instanceof Number n ? n.longValue() : 0L)
                .toList();
    }

    static Finding rowCount(long rows, List<Long> recent, int limit) {
        List<Long> days = recent.stream().filter(n -> n > 0).sorted().toList();
        String name = "行数";
        if (days.size() < MIN_HISTORY) {
            return new Finding(
                    "rows",
                    name,
                    rows == 0 ? Outcome.FAIL : Outcome.UNKNOWN,
                    rows == 0
                            ? "没有数据"
                            : "%,d 行，此前 7 天只有 %d 天有数据，无法比较".formatted(rows, days.size()));
        }
        // 奇数个时两个下标相同。
        long low = days.get((days.size() - 1) / 2);
        long high = days.get(days.size() / 2);
        double usual = (low + high) / 2.0;
        double change = (rows - usual) / usual * 100;
        return new Finding(
                "rows",
                name,
                Math.abs(change) > limit ? Outcome.FAIL : Outcome.PASS,
                String.format(
                        Locale.ROOT,
                        "%,d 行，前 7 天的中位数为 %,d 行，变化 %+.1f%%（上限 ±%d%%）",
                        rows,
                        Math.round(usual),
                        change,
                        limit));
    }

    static Finding nulls(DatasetField f, long missing, long rows, int limit) {
        String id = "null:" + f.key();
        String name = name(f) + "的空值率";
        if (rows == 0) {
            return new Finding(id, name, Outcome.UNKNOWN, "没有数据");
        }
        // 用整数比较，避免四舍五入后刚好等于上限。
        Outcome outcome = missing * 100 > rows * limit ? Outcome.FAIL : Outcome.PASS;
        return new Finding(
                id,
                name,
                outcome,
                String.format(
                        Locale.ROOT,
                        "%.2f%%（%,d / %,d 行，上限 %d%%）",
                        missing * 100.0 / rows,
                        missing,
                        rows,
                        limit));
    }

    static Finding duplicates(List<DatasetField> keys, long groups, long covered, long rows) {
        String name =
                "主键（" + String.join("、", keys.stream().map(QualityService::name).toList()) + "）";
        if (rows == 0) {
            return new Finding("keys", name, Outcome.UNKNOWN, "没有数据");
        }
        return groups == 0
                ? new Finding("keys", name, Outcome.PASS, "没有重复")
                : new Finding(
                        "keys",
                        name,
                        Outcome.FAIL,
                        String.format(Locale.ROOT, "%,d 组主键重复，涉及 %,d 行", groups, covered));
    }
}

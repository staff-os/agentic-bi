package io.staffos.quality;

import io.staffos.common.Scope;
import io.staffos.freshness.FreshnessService;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.result.QueryQuality.Coverage;
import io.staffos.query.result.QueryQuality.Outcome;
import io.staffos.query.time.ResolvedTime.Period;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 按实际查询范围读取质量证据，不查业务库，不使用通知去重的历史失败集合。 */
public final class QualityAssessment implements QualityLookup {
    public static final Duration RETENTION = Duration.ofDays(90);

    /** 同一数据集、规则版本和业务日只返回最后一次有效提交。 */
    @FunctionalInterface
    public interface History {
        List<Evidence> read(String tenant, List<String> datasets, String source, Instant cutoff);
    }

    public record Evidence(
            String dataset,
            @Nullable String binding,
            @Nullable LocalDate day,
            boolean whole,
            Outcome outcome,
            @Nullable String reason,
            boolean current,
            long sourceVersion,
            QualityPolicy policy,
            java.util.Set<String> unresolved,
            boolean enabled,
            long seq,
            long ruleRev) {
        public Evidence(
                String dataset,
                @Nullable String binding,
                @Nullable LocalDate day,
                boolean whole,
                Outcome outcome,
                @Nullable String reason,
                boolean current,
                long sourceVersion) {
            this(
                    dataset,
                    binding,
                    day,
                    whole,
                    outcome,
                    reason,
                    current,
                    sourceVersion,
                    QualityPolicy.DEFAULT,
                    java.util.Set.of(),
                    true,
                    0,
                    0);
        }
    }

    private final History history;
    private final Clock clock;
    private final ZoneId zone;

    public QualityAssessment(History history, Clock clock, ZoneId zone) {
        this.history = history;
        this.clock = clock;
        this.zone = zone;
    }

    /** 批量评估同一数据源下的多个数据集，复用一次质量证据查询避免 N+1。 */
    public Map<String, QueryQuality> assessEach(Scope scope, List<Target> targets, String version) {
        if (targets.isEmpty()) {
            return Map.of();
        }
        List<String> keys = targets.stream().map(Target::dataset).toList();
        Instant now = clock.instant();
        String source = targets.getFirst().source();
        List<Evidence> runs = history.read(scope.tenant(), keys, source, now.minus(RETENTION));
        Map<String, List<Evidence>> all =
                runs.stream().collect(Collectors.groupingBy(Evidence::dataset));
        boolean changed =
                !runs.isEmpty()
                        && !version.equals(
                                FreshnessService.versionToken(
                                        runs.getFirst().sourceVersion(), now));
        var result = new java.util.LinkedHashMap<String, QueryQuality>();
        for (var target : targets) {
            List<Evidence> dsRuns = all.getOrDefault(target.dataset(), List.of());
            QueryQuality part = decide(target, dsRuns, changed);
            if (!dsRuns.isEmpty()) {
                var refs =
                        dsRuns.stream()
                                .filter(e ->
                                        e.whole()
                                                || e.day() == null
                                                || includes(target.periods(), e.day()))
                                .map(e ->
                                        e.dataset()
                                                + ":"
                                                + e.ruleRev()
                                                + ":"
                                                + e.seq()
                                                + ":"
                                                + e.policy().rev())
                                .sorted()
                                .toList();
                part = part.referenced(io.staffos.common.Hashing.sha256(refs.toString()));
            }
            result.put(target.dataset(), part);
        }
        return result;
    }

    @Override
    public QueryQuality assess(Scope scope, List<Target> targets, String version) {
        if (targets.isEmpty()) {
            return QueryQuality.unavailable();
        }
        List<String> keys = targets.stream().map(Target::dataset).toList();
        Instant now = clock.instant();
        String source = targets.getFirst().source();
        List<Evidence> runs = history.read(scope.tenant(), keys, source, now.minus(RETENTION));
        Map<String, List<Evidence>> all =
                runs.stream().collect(Collectors.groupingBy(Evidence::dataset));
        boolean changed =
                !runs.isEmpty()
                        && !version.equals(
                                FreshnessService.versionToken(
                                        runs.getFirst().sourceVersion(), now));
        List<QueryQuality> parts =
                targets.stream()
                        .map(t -> decide(t, all.getOrDefault(t.dataset(), List.of()), changed))
                        .toList();
        QueryQuality summary = java.util.Objects.requireNonNull(QueryQuality.combine(parts));
        if (runs.isEmpty()) {
            return summary;
        }
        // 暴露的只有版本摘要，不包含数据集名称、字段和原始检查计数。
        var refs =
                runs.stream()
                        .filter(e ->
                                targets.stream()
                                        .anyMatch(t ->
                                                t.dataset().equals(e.dataset())
                                                        && (e.whole()
                                                                || e.day() == null
                                                                || includes(t.periods(), e.day()))))
                        .map(e ->
                                e.dataset()
                                        + ":"
                                        + e.ruleRev()
                                        + ":"
                                        + e.seq()
                                        + ":"
                                        + e.policy().rev())
                        .sorted()
                        .toList();
        return summary.referenced(io.staffos.common.Hashing.sha256(refs.toString()));
    }

    private QueryQuality decide(Target target, List<Evidence> history, boolean changed) {
        QualityPolicy policy =
                history.isEmpty() ? QualityPolicy.DEFAULT : history.getFirst().policy();
        boolean enabled = !history.isEmpty() && history.getFirst().enabled();
        var result =
                changed
                        ? QueryQuality.summary(
                                Outcome.UNKNOWN, Coverage.UNKNOWN, List.of("SOURCE_CHANGED"))
                        : part(target, enabled ? history : List.of());
        if (policy.mode() == QualityPolicy.Mode.NOTICE) {
            return result;
        }
        if (policy.mode() == QualityPolicy.Mode.REQUIRE_FULL
                && (result.coverage() != Coverage.FULL || result.outcome() != Outcome.PASS)) {
            return result.hold("FULL_CHECK_REQUIRED");
        }
        boolean open =
                history.stream()
                        .anyMatch(e ->
                                (e.whole()
                                                || e.day() == null
                                                || includes(target.periods(), e.day()))
                                        && policy.critical(e.unresolved()));
        if (open) {
            return result.hold("UNRESOLVED_CRITICAL");
        }
        // 升级前的检查没有项目级历史，不能据此解除严重失败。
        if (result.outcome() == Outcome.FAIL
                && policy.severityByRule().containsValue(QualityPolicy.Severity.CRITICAL)
                && history.stream()
                        .anyMatch(e -> e.outcome() == Outcome.FAIL && e.unresolved().isEmpty())) {
            return result.hold("RECHECK_REQUIRED");
        }
        return result;
    }

    private static Outcome worst(List<Outcome> statuses) {
        if (statuses.contains(Outcome.FAIL)) {
            return Outcome.FAIL;
        }
        if (statuses.contains(Outcome.UNKNOWN)) {
            return Outcome.UNKNOWN;
        }
        return statuses.contains(Outcome.UNCHECKED) ? Outcome.UNCHECKED : Outcome.PASS;
    }

    private QueryQuality part(Target target, List<Evidence> history) {
        if (history.isEmpty()) {
            return QueryQuality.summary(
                    Outcome.UNCHECKED, Coverage.NONE, List.of("NOT_CONFIGURED"));
        }
        if (!target.zone().equals(zone.getId())
                || !target.primaryTime()
                || target.periods().isEmpty()) {
            return QueryQuality.summary(
                    Outcome.UNKNOWN, Coverage.UNKNOWN, List.of("SCOPE_UNKNOWN"));
        }
        long requested = days(target.periods());
        if (requested <= 0) {
            return QueryQuality.summary(
                    Outcome.UNKNOWN, Coverage.UNKNOWN, List.of("SCOPE_UNKNOWN"));
        }
        List<Outcome> states = new ArrayList<>();
        LocalDate last = null;
        long checked = 0;
        for (Evidence run : history) {
            if (run.day() != null && !includes(target.periods(), run.day())) {
                continue;
            }
            if (!target.binding().equals(run.binding())
                    || !run.current()
                    || !"COMPLETED".equals(run.reason())) {
                states.add(Outcome.UNKNOWN);
                continue;
            }
            if (run.whole()) {
                return QueryQuality.summary(run.outcome(), Coverage.FULL, List.of("WHOLE_TABLE"));
            }
            if (run.day() == null) {
                states.add(Outcome.UNKNOWN);
                continue;
            }
            checked++;
            last = last == null || last.isBefore(run.day()) ? run.day() : last;
            states.add(run.outcome());
        }
        return summarize(states, checked, requested, last);
    }

    private static QueryQuality summarize(
            List<Outcome> states, long checked, long requested, @Nullable LocalDate last) {
        Coverage coverage =
                checked == 0
                        ? Coverage.NONE
                        : checked == requested ? Coverage.FULL : Coverage.PARTIAL;
        List<String> reasons = new ArrayList<>();
        if (coverage != Coverage.FULL) {
            reasons.add(checked == 0 ? "NO_COVERAGE" : "PARTIAL_PERIOD");
        }
        if (states.contains(Outcome.UNKNOWN)) {
            reasons.add("INSUFFICIENT_EVIDENCE");
        }
        return new QueryQuality(
                states.isEmpty() ? Outcome.UNKNOWN : worst(states),
                coverage,
                checked,
                requested,
                last,
                "NOTICE",
                reasons);
    }

    private static boolean includes(List<Period> periods, LocalDate day) {
        return periods.stream()
                .anyMatch(p ->
                        !day.isBefore(p.start())
                                && !day.isAfter(p.end())
                                && (p.only() == null
                                        || java.util.Objects.requireNonNull(p.only())
                                                .dates()
                                                .contains(day)));
    }

    /** 区间按起点合并，工作日等离散日期只补入连续范围之外的日期。 */
    private static long days(List<Period> periods) {
        List<Period> ranges =
                periods.stream()
                        .filter(p -> p.only() == null)
                        .sorted(Comparator.comparing(Period::start))
                        .toList();
        long total = 0;
        long next = Long.MIN_VALUE;
        for (Period range : ranges) {
            long end = range.end().toEpochDay() + 1;
            total += Math.max(0, end - Math.max(next, range.start().toEpochDay()));
            next = Math.max(next, end);
        }
        HashSet<LocalDate> extra = new HashSet<>();
        for (Period period : periods) {
            if (period.only() != null) {
                for (LocalDate day : java.util.Objects.requireNonNull(period.only()).dates()) {
                    if (!includes(ranges, day)) {
                        extra.add(day);
                    }
                }
            }
        }
        return total + extra.size();
    }
}

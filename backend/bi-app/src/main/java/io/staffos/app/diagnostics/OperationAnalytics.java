package io.staffos.app.diagnostics;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/** 只对接收时间落在窗口内的操作计数。不用 HTTP 成功、差评或渲染回执推断答案正确。 */
public final class OperationAnalytics {
    private OperationAnalytics() {}

    public enum Filter {
        ALL,
        IMPACTED,
        OPEN,
        FEEDBACK,
        REVIEW,
        WRONG,
        CLARIFY,
        PENDING,
        LATE,
        BLOCKED,
        FALLBACK,
        UNKNOWN,
        FAILED
    }

    public record OperationAction(
            long revision, String decision, String basis, boolean mine, @Nullable Instant at) {
        static final OperationAction NONE = new OperationAction(0, "", "", false, null);
    }

    public record OperationExample(
            String id,
            Instant at,
            String entry,
            String intent,
            long version,
            String status,
            String outcome,
            String reason,
            long elapsedMs,
            String delivery,
            boolean fallback,
            boolean edited,
            boolean truncated,
            boolean negative,
            boolean eligible,
            boolean late,
            String issue,
            OperationAction review,
            OperationAction handling) {}

    record Sample(
            Operation.Snapshot s,
            int level,
            @Nullable Long renderMs,
            boolean recovered,
            boolean negative,
            boolean persisted,
            boolean saved,
            OperationAction review,
            OperationAction handling,
            Instant now) {
        boolean accepted() {
            return !"REJECTED".equals(s.status());
        }

        boolean due() {
            return accepted() && !now.isBefore(s.startedAt().plusMillis(s.timeoutMs()));
        }

        boolean late() {
            return s.late() || (due() && "RUNNING".equals(s.status()));
        }

        boolean stopped() {
            return "STOPPED".equals(s.status());
        }

        boolean counted() {
            return due() && !(stopped() && !late());
        }

        boolean complete() {
            return "COMPLETED".equals(s.status());
        }

        boolean successful() {
            return complete() && ("DATA".equals(s.outcome()) || "REPORT".equals(s.outcome()));
        }

        boolean eligible() {
            return successful() && saved && persisted;
        }

        boolean reviewed() {
            return review.decision().equals("CORRECT") || wrong();
        }

        boolean wrong() {
            return review.decision().equals("WRONG");
        }

        boolean failed() {
            return "FAILED".equals(s.status())
                    || "TIMEOUT".equals(s.status())
                    || "REJECTED".equals(s.status()) && "INTERNAL".equals(s.reason());
        }

        boolean blocked() {
            return "QUALITY_HELD".equals(s.outcome()) || "REVIEW_BLOCKED".equals(s.outcome());
        }

        boolean clarification() {
            return "CLARIFICATION".equals(s.outcome());
        }

        boolean edited() {
            return s.facts() != null && s.facts().edited();
        }

        boolean choice() {
            return s.facts() != null && s.facts().choice();
        }

        boolean query() {
            return "ASK".equals(s.entry()) && "QUERY".equals(intent()) && !choice() && !edited();
        }

        boolean answerPending() {
            return eligible() && !reviewed();
        }

        boolean unknown() {
            return saved && level < 3;
        }

        boolean analysis() {
            return s.facts() != null
                    ? s.facts().analysis()
                    : !"ASK".equals(s.entry())
                            || s.stages().stream().anyMatch(step -> "PLAN".equals(step.stage()));
        }

        String intent() {
            return s.facts() == null ? "UNKNOWN" : s.facts().intent();
        }

        long version() {
            return s.facts() == null ? 0 : s.facts().version();
        }

        @Nullable String parent() {
            return s.facts() == null ? null : s.facts().parent();
        }

        String issue() {
            if (wrong()) {
                return "WRONG";
            }
            if (failed()) {
                return "FAILURE";
            }
            if (late()) {
                return "LATE";
            }
            if (level == 3) {
                return "DISPLAY";
            }
            if (blocked()) {
                return s.outcome();
            }
            if (s.fallback()) {
                return "FALLBACK";
            }
            if (negative && !reviewed()) {
                return "FEEDBACK";
            }
            return "";
        }

        boolean affected() {
            return !issue().isEmpty();
        }

        boolean open() {
            return affected() && !handling.decision().equals("CLOSED");
        }

        boolean matches(Filter filter) {
            return switch (filter) {
                case ALL -> true;
                case IMPACTED -> affected();
                case OPEN -> open();
                case FEEDBACK -> negative;
                case REVIEW -> eligible();
                case WRONG -> wrong();
                case CLARIFY -> clarification();
                case PENDING -> answerPending();
                case LATE -> late();
                case BLOCKED -> blocked();
                case FALLBACK -> s.fallback();
                case UNKNOWN -> unknown();
                case FAILED -> failed() || level == 3;
            };
        }

        OperationExample example() {
            String status = late() && "RUNNING".equals(s.status()) ? "TIMEOUT" : s.status();
            String delivery =
                    switch (level) {
                        case 4 -> "RENDERED";
                        case 3 -> "FAILED";
                        case 2 -> "RECEIVED";
                        case 1 -> "SENT";
                        default -> saved ? "SAVED" : "UNKNOWN";
                    };
            return new OperationExample(
                    s.operationId(),
                    s.startedAt(),
                    s.entry(),
                    intent(),
                    version(),
                    status,
                    s.outcome(),
                    "RUNNING".equals(s.status()) && late() ? "MISSING_TERMINAL" : s.reason(),
                    "RUNNING".equals(s.status())
                            ? Duration.between(s.startedAt(), now).toMillis()
                            : s.elapsedMs(),
                    delivery,
                    s.fallback(),
                    edited(),
                    s.facts() != null && s.facts().truncated(),
                    negative,
                    eligible(),
                    late(),
                    issue(),
                    review,
                    handling);
        }
    }

    public record OperationCounts(
            int total,
            int accepted,
            int dispatchFailures,
            int due,
            int onTime,
            int stopped,
            int pending,
            int failed,
            int late,
            int saved,
            int rendered,
            int displayFailed,
            int unknown,
            int recovery,
            int timed,
            @Nullable Long p95Ms,
            int direct,
            int questions,
            int clarified,
            int edited,
            int blocked,
            int fallback,
            int negative,
            int eligible,
            int reviewed,
            int wrong,
            int insufficient,
            int affected,
            int open,
            int unlinked,
            int missingProjection,
            int missingTerminal,
            int legacy) {}

    private static int count(List<Sample> rows, Predicate<Sample> predicate) {
        return Math.toIntExact(rows.stream().filter(predicate).count());
    }

    private static final class CountsAccumulator {
        private int accepted;
        private int dispatchFailures;
        private int due;
        private int onTime;
        private int stopped;
        private int pending;
        private int failed;
        private int late;
        private int saved;
        private int rendered;
        private int displayFailed;
        private int unknown;
        private int recovery;
        private int direct;
        private int questions;
        private int clarified;
        private int edited;
        private int blocked;
        private int fallback;
        private int negative;
        private int eligible;
        private int reviewed;
        private int wrong;
        private int insufficient;
        private int affected;
        private int open;
        private int unlinked;
        private int missingProjection;
        private int missingTerminal;
        private int legacy;
        private final long[] durations;
        private int timed;

        private CountsAccumulator(int size) {
            this.durations = new long[size];
        }

        private void add(Sample x) {
            addLifecycle(x);
            addDelivery(x);
            addQuality(x);
            addIntegrity(x);
        }

        private void addLifecycle(Sample x) {
            boolean isDue = x.due();
            boolean isLate = x.late();
            boolean isRunning = "RUNNING".equals(x.s.status());
            if (x.accepted()) {
                accepted++;
            } else if (x.failed()) {
                dispatchFailures++;
            }
            if (x.counted()) {
                due++;
                if (x.complete() && !isLate) {
                    onTime++;
                }
            }
            if (x.stopped()) {
                stopped++;
            }
            if (isRunning && !isDue) {
                pending++;
            }
            if (x.failed()) {
                failed++;
            }
            if (isLate) {
                late++;
            }
        }

        private void addDelivery(Sample x) {
            if (x.saved) {
                saved++;
            }
            if (x.level == 4) {
                rendered++;
                if (x.recovered) {
                    recovery++;
                }
                if (x.renderMs != null) {
                    durations[timed++] = x.renderMs;
                }
            } else if (x.level == 3) {
                displayFailed++;
            }
            if (x.unknown()) {
                unknown++;
            }
        }

        private void addQuality(Sample x) {
            if (x.query()) {
                questions++;
                if (x.successful()) {
                    direct++;
                }
            }
            if (x.clarification()) {
                clarified++;
            }
            if (x.edited()) {
                edited++;
            }
            if (x.blocked()) {
                blocked++;
            }
            if (x.s.fallback()) {
                fallback++;
            }
            if (x.negative) {
                negative++;
            }
            if (x.eligible()) {
                eligible++;
            }
        }

        private void addIntegrity(Sample x) {
            if (x.reviewed()) {
                reviewed++;
            }
            if (x.wrong()) {
                wrong++;
            }
            if ("INSUFFICIENT".equals(x.review.decision())) {
                insufficient++;
            }
            if (x.affected()) {
                affected++;
                if (x.open()) {
                    open++;
                }
            }
            if (x.choice() && x.parent() == null) {
                unlinked++;
            }
            if (!x.persisted) {
                missingProjection++;
            }
            if (x.due() && !x.saved && "RUNNING".equals(x.s.status())) {
                missingTerminal++;
            }
            if (x.s.facts() == null) {
                legacy++;
            }
        }

        private OperationCounts build(int total) {
            Long p95Ms = null;
            if (timed > 0) {
                java.util.Arrays.sort(durations, 0, timed);
                p95Ms = durations[(timed * 95 - 1) / 100];
            }
            return new OperationCounts(
                    total,
                    accepted,
                    dispatchFailures,
                    due,
                    onTime,
                    stopped,
                    pending,
                    failed,
                    late,
                    saved,
                    rendered,
                    displayFailed,
                    unknown,
                    recovery,
                    timed,
                    p95Ms,
                    direct,
                    questions,
                    clarified,
                    edited,
                    blocked,
                    fallback,
                    negative,
                    eligible,
                    reviewed,
                    wrong,
                    insufficient,
                    affected,
                    open,
                    unlinked,
                    missingProjection,
                    missingTerminal,
                    legacy);
        }
    }

    static OperationCounts counts(List<Sample> rows) {
        var acc = new CountsAccumulator(rows.size());
        for (var x : rows) {
            acc.add(x);
        }
        return acc.build(rows.size());
    }

    public record OperationTrend(
            Instant from, int total, int affected, int rendered, int clarified) {}

    public record OperationSegment(String key, OperationCounts counts) {}

    public record OperationIncidentGroup(
            String cause, int affected, int open, Instant since, String example) {}

    public record OperationResolution(
            int mature, int solved, int waiting, int unanswered, int other, int unmapped) {}

    public record OperationOverview(
            Instant from,
            Instant until,
            int hours,
            boolean limited,
            int invalid,
            OperationCounts current,
            @Nullable OperationCounts previous,
            List<OperationTrend> trend,
            List<OperationSegment> routes,
            List<OperationSegment> versions,
            List<OperationSegment> intents,
            Map<String, Integer> clarifications,
            List<OperationIncidentGroup> incidents,
            OperationResolution resolution,
            int matched,
            int page,
            List<OperationExample> items) {}

    /** 只沿经过服务端核验的来源关系。重复点选同一澄清只解决一条链。 */
    static OperationResolution resolution(List<Sample> rows, Instant now) {
        Map<String, Sample> roots = new HashMap<>();
        Map<String, String> links = new HashMap<>();
        Map<String, String> progress = new HashMap<>();
        int unmapped = 0;
        for (var x : rows.reversed()) {
            var id = x.s.operationId();
            String root = x.parent() == null ? null : links.get(x.parent());
            if (root == null) {
                if (x.choice()) {
                    unmapped++;
                } else if (x.clarification()) {
                    links.put(id, id);
                    roots.put(id, x);
                }
                continue;
            }
            var start = roots.get(root).s.startedAt();
            if (x.s.startedAt().isBefore(start)
                    || x.s.startedAt()
                            .plusMillis(x.s.elapsedMs())
                            .isAfter(start.plus(Duration.ofDays(1)))) {
                continue;
            }
            if (x.clarification()) {
                links.put(id, root);
            }
            if (!"SOLVED".equals(progress.get(root))) {
                progress.put(
                        root, x.successful() ? "SOLVED" : x.clarification() ? "WAIT" : "OTHER");
            }
        }
        var mature =
                roots.values().stream()
                        .filter(x -> !x.s.startedAt().plus(Duration.ofDays(1)).isAfter(now))
                        .toList();
        int solved = count(mature, x -> "SOLVED".equals(progress.get(x.s.operationId())));
        int waiting = count(mature, x -> "WAIT".equals(progress.get(x.s.operationId())));
        int unanswered = count(mature, x -> !progress.containsKey(x.s.operationId()));
        return new OperationResolution(
                mature.size(),
                solved,
                waiting,
                unanswered,
                mature.size() - solved - waiting - unanswered,
                unmapped);
    }

    static OperationOverview overview(
            List<Sample> all,
            Instant now,
            int hours,
            Instant oldest,
            boolean limited,
            int invalid,
            Filter filter,
            int page) {
        Instant from = now.minus(Duration.ofHours(hours));
        var rows = all.stream().filter(x -> !x.s.startedAt().isBefore(from)).toList();
        var previous =
                oldest.isAfter(from.minus(Duration.ofHours(hours))) || limited || invalid > 0
                        ? null
                        : counts(all.stream().filter(x -> x.s.startedAt().isBefore(from)).toList());
        int width = hours / 24;
        long bucketMs = Duration.ofHours(width).toMillis();
        long fromMs = from.toEpochMilli();
        int[] bucketTotal = new int[24];
        int[] bucketAffected = new int[24];
        int[] bucketRendered = new int[24];
        int[] bucketClarified = new int[24];
        for (var x : rows) {
            long offset = x.s.startedAt().toEpochMilli() - fromMs;
            int idx = (int) (offset / bucketMs);
            if (idx >= 0 && idx < 24) {
                bucketTotal[idx]++;
                if (x.affected()) {
                    bucketAffected[idx]++;
                }
                if (x.level == 4) {
                    bucketRendered[idx]++;
                }
                if (x.clarification()) {
                    bucketClarified[idx]++;
                }
            }
        }
        List<OperationTrend> trend = new ArrayList<>(24);
        for (int i = 0; i < 24; i++) {
            trend.add(
                    new OperationTrend(
                            from.plus(Duration.ofHours((long) i * width)),
                            bucketTotal[i],
                            bucketAffected[i],
                            bucketRendered[i],
                            bucketClarified[i]));
        }
        var analysis = rows.stream().filter(Sample::analysis).toList();
        List<OperationSegment> routes =
                List.of(
                        new OperationSegment(
                                "STANDARD",
                                counts(rows.stream().filter(x -> !x.analysis()).toList())),
                        new OperationSegment("ANALYSIS", counts(analysis)));
        Map<Long, List<Sample>> groups = new TreeMap<>(java.util.Comparator.reverseOrder());
        Map<String, List<Sample>> incidents = new TreeMap<>();
        Map<String, List<Sample>> intents = new TreeMap<>();
        Map<String, Integer> clarifications = new TreeMap<>();
        for (var x : rows) {
            groups.computeIfAbsent(x.version(), k -> new ArrayList<>()).add(x);
            if (x.accepted()) {
                intents.computeIfAbsent(
                                "ASK".equals(x.s.entry()) ? x.intent() : "PLAN",
                                k -> new ArrayList<>())
                        .add(x);
                if (x.clarification()) {
                    String kind = x.s.facts() == null ? "" : x.s.facts().clarifyKind();
                    clarifications.merge(kind.isEmpty() ? "OTHER" : kind, 1, Integer::sum);
                }
            }
            if (x.affected()) {
                incidents.computeIfAbsent(x.issue(), k -> new ArrayList<>()).add(x);
            }
        }
        var versions =
                groups.entrySet().stream()
                        .limit(20)
                        .map(e ->
                                new OperationSegment(
                                        String.valueOf(e.getKey()), counts(e.getValue())))
                        .toList();
        var issues =
                incidents.entrySet().stream()
                        .map(e -> {
                            var values = e.getValue();
                            return new OperationIncidentGroup(
                                    e.getKey(),
                                    values.size(),
                                    count(values, Sample::open),
                                    values.getLast().s.startedAt(),
                                    values.getFirst().s.operationId());
                        })
                        .toList();
        var items = rows.stream().filter(x -> x.matches(filter)).toList();
        return new OperationOverview(
                from,
                now,
                hours,
                limited || oldest.isAfter(from),
                invalid,
                counts(rows),
                previous,
                trend,
                routes,
                versions,
                intents.entrySet().stream()
                        .map(e -> new OperationSegment(e.getKey(), counts(e.getValue())))
                        .toList(),
                Map.copyOf(clarifications),
                issues,
                resolution(rows, now),
                items.size(),
                page,
                items.stream().skip((long) page * 12).limit(12).map(Sample::example).toList());
    }
}

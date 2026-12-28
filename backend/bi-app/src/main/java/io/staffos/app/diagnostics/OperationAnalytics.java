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

    static OperationCounts counts(List<Sample> rows) {
        var duration =
                rows.stream()
                        .filter(x -> x.level == 4 && x.renderMs != null)
                        .mapToLong(x -> x.renderMs)
                        .sorted()
                        .toArray();
        return new OperationCounts(
                rows.size(),
                count(rows, Sample::accepted),
                count(rows, x -> !x.accepted() && x.failed()),
                count(rows, Sample::counted),
                count(rows, x -> x.counted() && x.complete() && !x.late()),
                count(rows, Sample::stopped),
                count(rows, x -> "RUNNING".equals(x.s.status()) && !x.due()),
                count(rows, Sample::failed),
                count(rows, Sample::late),
                count(rows, Sample::saved),
                count(rows, x -> x.level == 4),
                count(rows, x -> x.level == 3),
                count(rows, Sample::unknown),
                count(rows, x -> x.level == 4 && x.recovered),
                duration.length,
                duration.length == 0 ? null : duration[(duration.length * 95 - 1) / 100],
                count(rows, x -> x.query() && x.successful()),
                count(rows, Sample::query),
                count(rows, Sample::clarification),
                count(rows, Sample::edited),
                count(rows, Sample::blocked),
                count(rows, x -> x.s.fallback()),
                count(rows, Sample::negative),
                count(rows, Sample::eligible),
                count(rows, Sample::reviewed),
                count(rows, Sample::wrong),
                count(rows, x -> x.review.decision().equals("INSUFFICIENT")),
                count(rows, Sample::affected),
                count(rows, Sample::open),
                count(rows, x -> x.choice() && x.parent() == null),
                count(rows, x -> !x.persisted),
                count(rows, x -> x.due() && !x.saved && "RUNNING".equals(x.s.status())),
                count(rows, x -> x.s.facts() == null));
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
        List<OperationTrend> trend = new ArrayList<>();
        int width = hours / 24;
        for (int i = 0; i < 24; i++) {
            Instant start = from.plus(Duration.ofHours((long) i * width));
            var bucket =
                    rows.stream()
                            .filter(x ->
                                    !x.s.startedAt().isBefore(start)
                                            && x.s.startedAt()
                                                    .isBefore(start.plus(Duration.ofHours(width))))
                            .toList();
            trend.add(
                    new OperationTrend(
                            start,
                            bucket.size(),
                            count(bucket, Sample::affected),
                            count(bucket, x -> x.level == 4),
                            count(bucket, Sample::clarification)));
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

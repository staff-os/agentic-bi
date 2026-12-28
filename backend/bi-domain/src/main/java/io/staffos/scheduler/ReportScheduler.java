package io.staffos.scheduler;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.monitor.TaskCycle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.support.CronExpression;

/**
 * Fires due schedules. {@link #tick()} is called every minute (by a ShedLock-guarded task in the
 * app, so one instance runs it); each schedule runs at most once per fire time, missed fire times
 * collapse into one run. A report that fails review is withheld, never delivered.
 *
 * <p>A schedule on the recipients' permissions computes one report per recipient. Their progress is
 * stored, so a run that was interrupted continues at the next tick with those who are left, and one
 * recipient's failure does not affect the others.
 */
public final class ReportScheduler {
    /** How long a manual run computes before it leaves the remaining recipients to the next tick. */
    private static final Duration MANUAL = Duration.ofSeconds(20);

    /** A recipient's report that was started this long ago was interrupted. */
    private static final Duration ABANDONED = Duration.ofMinutes(15);

    /** How long a report waits for late data before it goes out with a warning. */
    public static final Duration HOLD = Duration.ofHours(4);

    /** Tells whether the data a report reads is still to be updated. */
    @FunctionalInterface
    public interface Lateness {
        /** Why the data is late, as people read it; null when it is there or cannot be told. */
        @Nullable String reason(ReportSchedule s);
    }

    public interface Store {
        void create(ReportSchedule s);

        /**
         * Replaces a schedule's definition.
         *
         * @param cursor count fire times from here on; null keeps the last run
         */
        void update(ReportSchedule s, @Nullable Instant cursor);

        void remove(String id);

        void enable(String id, boolean enabled, Instant now);

        List<ReportSchedule> list();

        Instant cursor(ReportSchedule s);

        boolean claim(String id, Instant expected, Instant now);

        void log(Delivery delivery);

        /**
         * Puts a report up for review, and records that as the member's result.
         *
         * @param member whose report it is; null for the owner's
         */
        void withhold(String plan, Instant at, @Nullable String member, ReportOutcome outcome);

        List<Delivery> history(String id);

        /**
         * Records a run with every member still to do, all at once.
         *
         * @param previous claim the cursor from here first; null for a run outside the cron
         * @return false when another node has claimed the run
         */
        boolean begin(ReportSchedule s, @Nullable Instant previous, Instant firedAt);

        /** Members whose report is still to be computed, oldest run first. */
        List<Todo> todo(Instant abandoned);

        /** Claims a member's report for this node; false when somebody else has it or it is done. */
        boolean take(Todo item, Instant now, Instant abandoned);

        /** Claims a withheld report of a member again after its review. */
        boolean reopen(Todo item, Instant now);

        /** Records a member's result, unless one has been recorded since the report was claimed. */
        void settle(Todo item, RecipientRun result);

        /** A run's members and how far each is. */
        List<RecipientRun> progress(String plan, Instant firedAt);
    }

    /**
     * One member's report in one run.
     *
     * @param plan schedule
     * @param firedAt the run
     * @param member the recipient
     */
    public record Todo(String plan, Instant firedAt, String member) {}

    private volatile java.util.function.Consumer<TaskCycle.Event> cycleObserver = event -> {};

    public void observeCycles(java.util.function.Consumer<TaskCycle.Event> observer) {
        cycleObserver = observer;
    }

    private TaskCycle cycle(ReportSchedule s, Instant at, boolean manual, Instant first) {
        return new TaskCycle(
                new TaskCycle.Key(
                        s.owner().tenant(),
                        s.id(),
                        "REPORT",
                        at,
                        manual,
                        first,
                        s.cron(),
                        s.zone()),
                cycleObserver);
    }

    private final @Nullable Store store;
    private final Clock clock;
    private final ReportRunner runner;
    private final DeliveryChannel channel;
    private final Map<String, ReportSchedule> schedules = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastFired = new ConcurrentHashMap<>();
    private volatile Lateness lateness = s -> null;
    private volatile java.util.function.Predicate<ReportSchedule> qualityHold = s -> false;

    public void waitForQuality(java.util.function.Predicate<ReportSchedule> check) {
        this.qualityHold = check;
    }

    private final List<Delivery> log = new CopyOnWriteArrayList<>();

    public ReportScheduler(Clock clock, ReportRunner runner, DeliveryChannel channel) {
        this(clock, runner, channel, null);
    }

    public ReportScheduler(
            Clock clock, ReportRunner runner, DeliveryChannel channel, @Nullable Store store) {
        this.store = store;
        this.clock = clock;
        this.runner = runner;
        this.channel = channel;
    }

    public void useLateness(Lateness check) {
        this.lateness = check;
    }

    private @Nullable String late(ReportSchedule s) {
        try {
            return lateness.reason(s);
        } catch (RuntimeException e) {
            // 查不到更新状态时照常运行，不因此漏发。
            return null;
        }
    }

    /** The report, headed by a warning when its data may not be updated yet. */
    private ReportOutcome compute(ReportSchedule s, @Nullable String member) {
        ReportOutcome o = runner.run(s, member);
        String late = o.passed() ? late(s) : null;
        return late == null
                ? o
                : new ReportOutcome(
                        true,
                        o.title(),
                        "数据可能未更新：" + late + "。\n" + o.body(),
                        o.credibility(),
                        o.issues(),
                        o.access());
    }

    public ReportSchedule register(ReportSchedule s) {
        if (!CronExpression.isValidExpression(s.cron())) {
            throw new BiException(ErrorCode.INVALID_QUERY, "Invalid cron expression " + s.cron());
        }
        try {
            nextFrom(s, s.createdAt());
        } catch (java.time.DateTimeException ex) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请检查时区");
        }
        if (store != null) {
            store.create(s);
        } else {
            schedules.put(s.id(), s);
        }
        return s;
    }

    /** Replaces a stored schedule's definition; a run in progress keeps the one it started with. */
    public void update(ReportSchedule s) {
        stored().update(s, null);
    }

    /** Lets a schedule run that waited for its addresses to be approved, from the next fire time. */
    public void approve(ReportSchedule s) {
        stored().update(s.approved(), clock.instant());
    }

    private Store stored() {
        if (store == null) {
            throw new IllegalStateException("This needs a store");
        }
        return store;
    }

    public void enable(String id, boolean enabled) {
        if (store != null) {
            store.enable(id, enabled, clock.instant());
        } else {
            schedules.computeIfPresent(id, (k, s) -> s.withEnabled(enabled));
            lastFired.put(id, clock.instant());
        }
    }

    public void remove(String id) {
        if (store != null) {
            store.remove(id);
            return;
        }
        schedules.remove(id);
        lastFired.remove(id);
    }

    public List<ReportSchedule> schedules() {
        return (store == null ? schedules.values() : store.list())
                .stream().sorted(Comparator.comparing(ReportSchedule::createdAt)).toList();
    }

    public List<Delivery> deliveries(String scheduleId) {
        if (store != null) {
            return store.history(scheduleId);
        }
        return log.stream().filter(d -> d.scheduleId().equals(scheduleId)).toList();
    }

    /** The next fire time after the last run (or registration). */
    public ZonedDateTime next(ReportSchedule s) {
        return nextFrom(s, cursor(s));
    }

    private Instant cursor(ReportSchedule s) {
        return store == null ? lastFired.getOrDefault(s.id(), s.createdAt()) : store.cursor(s);
    }

    private static ZonedDateTime nextFrom(ReportSchedule s, Instant from) {
        ZonedDateTime next = CronExpression.parse(s.cron()).next(from.atZone(ZoneId.of(s.zone())));
        if (next == null) {
            throw new BiException(ErrorCode.INVALID_QUERY, "Cron " + s.cron() + " never fires");
        }
        return next;
    }

    /** Runs every enabled schedule whose next fire time has passed. */
    public List<Delivery> tick() {
        Instant now = clock.instant();
        List<Delivery> ran = new ArrayList<>();
        Map<String, Instant> begun = new java.util.LinkedHashMap<>();
        for (ReportSchedule s : schedules()) {
            if (!s.enabled() || !s.unapproved().isEmpty()) {
                continue;
            }
            Instant previous = cursor(s);
            ZonedDateTime due = nextFrom(s, previous);
            if (due.toInstant().isAfter(now)) {
                continue;
            }
            // Collapse missed fire times: the run counts for the latest one that has passed.
            ZonedDateTime latest = due;
            CronExpression cron = CronExpression.parse(s.cron());
            ZonedDateTime n = cron.next(latest);
            while (n != null && !n.toInstant().isAfter(now)) {
                latest = n;
                n = cron.next(latest);
            }
            TaskCycle cycle = cycle(s, latest.toInstant(), false, due.toInstant());
            if (s.holds()
                    && now.isBefore(latest.toInstant().plus(HOLD))
                    && (late(s) != null || qualityHold.test(s))) {
                cycle.record("WAITING");
                continue;
            }
            if (s.perRecipient()) {
                if (stored().begin(s, previous, latest.toInstant())) {
                    begun.put(s.id(), latest.toInstant());
                    cycle.members(s.members().size() * s.channels().size());
                }
                continue;
            }
            if (store != null) {
                if (!store.claim(s.id(), previous, latest.toInstant())) {
                    continue;
                }
            } else {
                lastFired.put(s.id(), latest.toInstant());
            }
            ran.add(observed(s, latest.toInstant(), cycle));
        }
        if (store != null) {
            work(store.todo(clock.instant().minus(ABANDONED)), null);
            begun.forEach((id, firedAt) -> ran.add(summary(id, firedAt)));
        }
        return ran;
    }

    /** Runs a schedule now, outside its cron. */
    public Delivery runNow(String id) {
        ReportSchedule s =
                schedules().stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
        if (s == null) {
            throw new BiException(ErrorCode.NOT_FOUND, "No schedule " + id);
        }
        if (!s.unapproved().isEmpty()) {
            throw new BiException(ErrorCode.CONFLICT, "站外收件邮箱还在等待管理员批准，批准前不会运行");
        }
        // stored times keep microseconds; members are looked up by this one
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (!s.perRecipient()) {
            return observed(s, now, cycle(s, now, true, now));
        }
        stored().begin(s, null, now);
        TaskCycle cycle = cycle(s, now, true, now);
        cycle.members(s.members().size() * s.channels().size());
        work(s.members().stream().map(m -> new Todo(s.id(), now, m)).toList(), now.plus(MANUAL));
        return summary(s.id(), now);
    }

    /**
     * Computes one member's withheld report again after its review. Nobody else gets anything.
     *
     * @return the member's new result
     */
    public RecipientRun recheck(String id, Instant firedAt, String member) {
        Todo item = new Todo(id, firedAt, member);
        ReportSchedule s =
                schedules().stream()
                        .filter(x -> x.id().equals(id))
                        .findFirst()
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "No schedule " + id));
        if (!stored().reopen(item, clock.instant())) {
            throw new BiException(ErrorCode.CONFLICT, "这位收件人的报告已重新生成，请刷新记录");
        }
        compute(s, item);
        return stored().progress(id, firedAt).stream()
                .filter(r -> r.user().equals(member))
                .findFirst()
                .orElseThrow();
    }

    private Delivery summary(String id, Instant firedAt) {
        return Delivery.of(id, firedAt, stored().progress(id, firedAt));
    }

    /** Computes the reports nobody else has taken, starting none after the deadline. */
    private void work(List<Todo> items, @Nullable Instant deadline) {
        Map<String, ReportSchedule> known = new java.util.HashMap<>();
        schedules().forEach(s -> known.put(s.id(), s));
        for (Todo item : items) {
            Instant now = clock.instant();
            if (deadline != null && now.isAfter(deadline)) {
                return;
            }
            ReportSchedule s = known.get(item.plan());
            if (s != null && stored().take(item, now, now.minus(ABANDONED))) {
                compute(s, item);
            }
        }
    }

    private void compute(ReportSchedule s, Todo item) {
        String member = item.member();
        try {
            ReportOutcome outcome = compute(s, member);
            if (outcome.passed()) {
                channel.deliver(s, member, outcome, item.firedAt());
            } else {
                stored().withhold(s.id(), item.firedAt(), member, outcome);
            }
        } catch (ReportSkipped e) {
            stored().settle(
                            item,
                            new RecipientRun(
                                    member,
                                    RecipientRun.State.SKIPPED,
                                    String.valueOf(e.getMessage()),
                                    null));
        } catch (RuntimeException e) {
            // The owner reads this, and the message could tell what the member may see.
            stored().settle(
                            item,
                            new RecipientRun(
                                    member, RecipientRun.State.FAILED, "生成或投递失败，请稍后重新运行", null));
        }
    }

    private Delivery observed(ReportSchedule schedule, Instant firedAt, TaskCycle cycle) {
        cycle.record("RUNNING");
        var result = cycle.during(() -> run(schedule, firedAt));
        cycle.record(result.status().name());
        return result;
    }

    private Delivery run(ReportSchedule s, Instant firedAt) {
        Delivery d;
        try {
            ReportOutcome outcome = compute(s, (String) null);
            if (!outcome.passed()) {
                if (store != null) {
                    store.withhold(s.id(), firedAt, null, outcome);
                }
                d =
                        new Delivery(
                                s.id(),
                                firedAt,
                                Delivery.Status.WITHHELD,
                                "审查未通过，已转人工复核：" + String.join("；", outcome.issues()),
                                null);
            } else {
                DeliveryChannel.Receipt receipt = channel.deliver(s, null, outcome, firedAt);
                d =
                        new Delivery(
                                s.id(),
                                firedAt,
                                Delivery.Status.DELIVERED,
                                receipt.summary() + "（可信度 " + outcome.credibility() + "）",
                                receipt.reportId());
            }
        } catch (RuntimeException e) {
            d =
                    new Delivery(
                            s.id(),
                            firedAt,
                            Delivery.Status.FAILED,
                            String.valueOf(e.getMessage()),
                            null);
        }
        if (store != null) {
            store.log(d);
        } else {
            log.add(d);
        }
        return d;
    }
}

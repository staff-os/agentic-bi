package io.staffos.scheduler;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.scheduling.support.CronExpression;

/**
 * Fires due schedules. {@link #tick()} is called every minute (by a ShedLock-guarded task in the
 * app, so one instance runs it); each schedule runs at most once per fire time, missed fire times
 * collapse into one run. A report that fails review is withheld, never delivered.
 */
public final class ReportScheduler {
  public interface Store {
    void create(ReportSchedule s);

    void remove(String id);

    void enable(String id, boolean enabled, Instant now);

    List<ReportSchedule> list();

    Instant cursor(ReportSchedule s);

    boolean claim(String id, Instant expected, Instant now);

    void log(Delivery delivery);

    void withhold(String plan, Instant at, ReportOutcome outcome);

    List<Delivery> history(String id);
  }

  private final Store store;
  private final Clock clock;
  private final ReportRunner runner;
  private final DeliveryChannel channel;
  private final Map<String, ReportSchedule> schedules = new ConcurrentHashMap<>();
  private final Map<String, Instant> lastFired = new ConcurrentHashMap<>();
  private final List<Delivery> log = new CopyOnWriteArrayList<>();

  public ReportScheduler(Clock clock, ReportRunner runner, DeliveryChannel channel) {
    this(clock, runner, channel, null);
  }

  public ReportScheduler(Clock clock, ReportRunner runner, DeliveryChannel channel, Store store) {
    this.store = store;
    this.clock = clock;
    this.runner = runner;
    this.channel = channel;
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
    for (ReportSchedule s : schedules()) {
      if (!s.enabled()) {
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
      if (store != null) {
        if (!store.claim(s.id(), previous, latest.toInstant())) {
          continue;
        }
      } else {
        lastFired.put(s.id(), latest.toInstant());
      }
      ran.add(run(s, latest.toInstant()));
    }
    return ran;
  }

  /** Runs a schedule now, outside its cron. */
  public Delivery runNow(String id) {
    ReportSchedule s = schedules().stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
    if (s == null) {
      throw new BiException(ErrorCode.NOT_FOUND, "No schedule " + id);
    }
    return run(s, clock.instant());
  }

  private Delivery run(ReportSchedule s, Instant firedAt) {
    Delivery d;
    try {
      ReportOutcome outcome = runner.run(s);
      if (!outcome.passed()) {
        if (store != null) {
          store.withhold(s.id(), firedAt, outcome);
        }
        d =
            new Delivery(
                s.id(),
                firedAt,
                Delivery.Status.WITHHELD,
                "审查未通过，已转人工复核：" + String.join("；", outcome.issues()),
                null);
      } else {
        DeliveryChannel.Receipt receipt = channel.deliver(s, outcome, firedAt);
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
              s.id(), firedAt, Delivery.Status.FAILED, String.valueOf(e.getMessage()), null);
    }
    if (store != null) {
      store.log(d);
    } else {
      log.add(d);
    }
    return d;
  }
}

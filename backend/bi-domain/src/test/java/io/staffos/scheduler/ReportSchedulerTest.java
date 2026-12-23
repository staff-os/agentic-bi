package io.staffos.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.Scope;
import io.staffos.monitor.Channel;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ReportSchedulerTest {
  private static final ZoneId SH = ZoneId.of("Asia/Shanghai");
  private final AtomicReference<Instant> now =
      new AtomicReference<>(at(14, 10, 0)); // Mon 2026-12-14
  private final Clock clock =
      new Clock() {
        @Override
        public ZoneId getZone() {
          return SH;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return this;
        }

        @Override
        public Instant instant() {
          return now.get();
        }
      };
  private final List<String> sent = new ArrayList<>();
  private final List<Instant> runs = new ArrayList<>();
  private final AtomicReference<ReportOutcome> next =
      new AtomicReference<>(new ReportOutcome(true, "经营周报", "...", "HIGH", List.of()));
  private final ReportScheduler scheduler =
      new ReportScheduler(
          clock,
          (s, m) -> next.get(),
          (s, m, o, at) -> {
            sent.add(s.id() + ":" + o.title());
            runs.add(at);
            return new DeliveryChannel.Receipt("rep_1", "已入队");
          });

  private static Instant at(int day, int hour, int minute) {
    return java.time.LocalDateTime.of(2026, 12, day, hour, minute).toInstant(ZoneOffset.ofHours(8));
  }

  private ReportSchedule weekly(String id, Instant created) {
    Scope owner = new Scope("t1", "w1", "sam", Set.of("analyst"), Map.of(), 1);
    return new ReportSchedule(
        id,
        "经营周报",
        owner,
        "weekly-business-report",
        "0 0 9 * * MON",
        "Asia/Shanghai",
        Map.of(),
        List.of("ops@example.com"),
        true,
        created,
        List.of(Channel.EMAIL),
        List.of(),
        ReportSchedule.Basis.OWNER,
        List.of());
  }

  @Test
  void runsOncePerFireTime() {
    scheduler.register(weekly("s1", at(14, 10, 0)));
    assertThat(scheduler.next(scheduler.schedules().get(0)).toLocalDate())
        .hasToString("2026-12-21");
    assertThat(scheduler.tick()).isEmpty();
    now.set(at(21, 9, 0).plusSeconds(30));
    assertThat(scheduler.tick())
        .singleElement()
        .satisfies(d -> assertThat(d.status()).isEqualTo(Delivery.Status.DELIVERED));
    assertThat(scheduler.tick()).isEmpty();
    assertThat(sent).containsExactly("s1:经营周报");
    assertThat(runs).containsExactly(at(21, 9, 0));
    assertThat(scheduler.deliveries("s1").getFirst())
        .satisfies(d -> {
          assertThat(d.reportId()).isEqualTo("rep_1");
          assertThat(d.detail()).isEqualTo("已入队（可信度 HIGH）");
        });
  }

  @Test
  void missedFireTimesCollapseIntoOneRun() {
    scheduler.register(weekly("s2", at(1, 10, 0)));
    now.set(at(21, 12, 0)); // three Mondays passed: 7th, 14th, 21st
    List<Delivery> ran = scheduler.tick();
    assertThat(ran).singleElement().satisfies(d -> assertThat(d.firedAt()).isEqualTo(at(21, 9, 0)));
    assertThat(scheduler.tick()).isEmpty();
  }

  @Test
  void reportsThatFailReviewAreWithheld() {
    scheduler.register(weekly("s3", at(14, 10, 0)));
    next.set(new ReportOutcome(false, "经营周报", "...", "LOW", List.of("GMV 数字与证据不符")));
    Delivery d = scheduler.runNow("s3");
    assertThat(d.status()).isEqualTo(Delivery.Status.WITHHELD);
    assertThat(d.detail()).contains("GMV 数字与证据不符");
    assertThat(d.reportId()).isNull();
    assertThat(sent).isEmpty();
  }

  @Test
  void failuresAreLoggedNotThrown() {
    ReportScheduler broken =
        new ReportScheduler(
            clock,
            (s, m) -> {
              throw new IllegalStateException("warehouse down");
            },
            (s, m, o, at) -> new DeliveryChannel.Receipt(null, ""));
    broken.register(weekly("s4", at(14, 10, 0)));
    assertThat(broken.runNow("s4").status()).isEqualTo(Delivery.Status.FAILED);
    assertThat(broken.deliveries("s4")).hasSize(1);
  }

  @Test
  void pausedAndInvalidSchedules() {
    ReportSchedule paused = weekly("s5", at(1, 10, 0));
    scheduler.register(
        new ReportSchedule(
            paused.id(),
            paused.name(),
            paused.owner(),
            paused.skill(),
            paused.cron(),
            paused.zone(),
            paused.variables(),
            paused.recipients(),
            false,
            paused.createdAt(),
            List.of(Channel.EMAIL),
            List.of(),
            ReportSchedule.Basis.OWNER,
            List.of()));
    now.set(at(21, 12, 0));
    assertThat(scheduler.tick()).isEmpty();
    assertThatThrownBy(() ->
            scheduler.register(
                new ReportSchedule(
                    "bad",
                    "x",
                    paused.owner(),
                    "s",
                    "every monday",
                    "Asia/Shanghai",
                    Map.of(),
                    List.of(),
                    true,
                    at(1, 0, 0),
                    List.of(Channel.EMAIL),
                    List.of(),
                    ReportSchedule.Basis.OWNER,
                    List.of())))
        .hasMessageContaining("cron");
  }
}

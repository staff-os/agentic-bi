package io.staffos.app.web;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.scheduler.Delivery;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Report subscriptions. A schedule runs with its creator's permissions. */
@RestController
@RequestMapping("/api/v1/schedules")
public class ScheduleController {
  private final ReportScheduler scheduler;
  private final Clock clock;

  public ScheduleController(ReportScheduler scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * A new schedule.
   *
   * @param name display name
   * @param skill scenario skill
   * @param cron cron expression (seconds first)
   * @param zone time zone
   * @param variables plan variables
   * @param recipients addresses
   */
  public record NewSchedule(
      @NotBlank String name,
      @NotBlank String skill,
      @NotBlank String cron,
      String zone,
      Map<String, Object> variables,
      List<String> recipients) {}

  /**
   * A schedule as listed.
   *
   * @param id id
   * @param name name
   * @param skill skill
   * @param cron cron
   * @param next next fire time
   * @param owner owner user id
   */
  public record ScheduleView(
      String id, String name, String skill, String cron, String next, String owner) {}

  @GetMapping
  public List<ScheduleView> list() {
    Scope scope = CurrentScope.get();
    return scheduler.schedules().stream()
        .filter(s -> s.owner().tenant().equals(scope.tenant()))
        .filter(s -> scope.isAdmin() || s.owner().userId().equals(scope.userId()))
        .map(s ->
            new ScheduleView(
                s.id(),
                s.name(),
                s.skill(),
                s.cron(),
                scheduler.next(s).toString(),
                s.owner().userId()))
        .toList();
  }

  @Audited("schedule.create")
  @PostMapping
  public ScheduleView create(@RequestBody @Valid NewSchedule req) {
    // the identity, not the effective scope: grants are added again at every run
    Scope scope = CurrentScope.identity();
    ReportSchedule s =
        scheduler.register(
            new ReportSchedule(
                Ids.newId("sch"),
                req.name(),
                scope,
                req.skill(),
                req.cron(),
                req.zone() == null ? clock.getZone().getId() : req.zone(),
                req.variables(),
                req.recipients(),
                true,
                clock.instant()));
    return new ScheduleView(
        s.id(), s.name(), s.skill(), s.cron(), scheduler.next(s).toString(), scope.userId());
  }

  @Audited("schedule.run")
  @PostMapping("/{id}/run")
  public Delivery run(@PathVariable String id) {
    own(id);
    return scheduler.runNow(id);
  }

  @GetMapping("/{id}/deliveries")
  public List<Delivery> deliveries(@PathVariable String id) {
    own(id);
    return scheduler.deliveries(id);
  }

  @Audited("schedule.delete")
  @DeleteMapping("/{id}")
  public Map<String, Object> delete(@PathVariable String id) {
    own(id);
    scheduler.remove(id);
    return Map.of("deleted", id);
  }

  private void own(String id) {
    Scope scope = CurrentScope.get();
    ReportSchedule s =
        scheduler.schedules().stream()
            .filter(x -> x.id().equals(id))
            .findFirst()
            .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "No schedule " + id));
    if (!s.owner().tenant().equals(scope.tenant())
        || (!scope.isAdmin() && !s.owner().userId().equals(scope.userId()))) {
      throw new BiException(
          ErrorCode.PERMISSION_DENIED, "Schedule " + id + " belongs to another user");
    }
  }
}

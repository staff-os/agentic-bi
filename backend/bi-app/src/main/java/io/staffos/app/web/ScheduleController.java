package io.staffos.app.web;

import io.staffos.agent.AgentService;
import io.staffos.app.store.MailQueue;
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

  private final AgentService agent;
  private final MailQueue mail;
  private final io.staffos.app.store.ReportReviews reviews;

  public ScheduleController(
      ReportScheduler scheduler,
      Clock clock,
      AgentService agent,
      MailQueue mail,
      io.staffos.app.store.ReportReviews reviews) {
    this.reviews = reviews;
    this.mail = mail;
    this.agent = agent;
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
      String id,
      String name,
      String skill,
      String cron,
      String next,
      String owner,
      boolean enabled,
      Map<String, Object> variables,
      List<String> recipients) {}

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
                scheduler.next(s).toInstant().toString(),
                s.owner().userId(),
                s.enabled(),
                s.variables(),
                s.recipients()))
        .toList();
  }

  @Audited("schedule.create")
  @PostMapping
  public ScheduleView create(@RequestBody @Valid NewSchedule req) {
    // the identity, not the effective scope: grants are added again at every run
    Scope scope = CurrentScope.identity();
    if (!io.staffos.monitor.MonitorService.canCreate(CurrentScope.get())) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "查看者不能新建周报");
    }
    if (!"weekly-business-report".equals(req.skill()) || req.name().length() > 100) {
      throw new BiException(ErrorCode.INVALID_REQUEST, "请检查周报名称或类型");
    }
    MailQueue.validate(req.recipients());
    var options = req.variables() == null ? Map.<String, Object>of() : req.variables();
    var requestOptions = new java.util.LinkedHashMap<>(options);
    requestOptions.putIfAbsent("title", req.name());
    var validated = agent.reportVariables(requestOptions, CurrentScope.get());
    Map<String, Object> vars =
        Map.of(
            "metrics",
            validated.get("metrics"),
            "dimensions",
            validated.get("dimensions"),
            "template",
            options.getOrDefault("template", "detail"),
            "title",
            validated.get("title"));
    ReportSchedule s =
        scheduler.register(
            new ReportSchedule(
                Ids.newId("sch"),
                req.name(),
                scope,
                req.skill(),
                req.cron(),
                req.zone() == null ? clock.getZone().getId() : req.zone(),
                vars,
                req.recipients(),
                true,
                clock.instant()));
    return new ScheduleView(
        s.id(),
        s.name(),
        s.skill(),
        s.cron(),
        scheduler.next(s).toInstant().toString(),
        scope.userId(),
        s.enabled(),
        s.variables(),
        s.recipients());
  }

  public record Decision(
      @jakarta.validation.constraints.NotNull Boolean approve, @NotBlank String note) {}

  @GetMapping("/reviews")
  public List<io.staffos.app.store.ReportReviews.Item> reviews() {
    return reviews.list(CurrentScope.get());
  }

  @PostMapping("/reviews/{id}")
  @Audited("schedule.review")
  public Map<String, String> review(@PathVariable String id, @RequestBody @Valid Decision request) {
    return reviews.decide(CurrentScope.get(), id, request.approve(), request.note());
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

  @Audited("schedule.enable")
  @PostMapping("/{id}/enabled")
  @org.springframework.web.bind.annotation.ResponseStatus(
      org.springframework.http.HttpStatus.NO_CONTENT)
  public void enable(
      @PathVariable String id,
      @org.springframework.web.bind.annotation.RequestParam boolean enabled) {
    own(id);
    scheduler.enable(id, enabled);
  }

  @GetMapping("/{id}/mail")
  public List<MailQueue.Status> messages(@PathVariable String id) {
    own(id);
    return mail.history(id);
  }

  @PostMapping("/{id}/mail/{mailId}/retry")
  @Audited("schedule.mail.retry")
  @org.springframework.web.bind.annotation.ResponseStatus(
      org.springframework.http.HttpStatus.NO_CONTENT)
  public void retry(@PathVariable String id, @PathVariable long mailId) {
    own(id);
    mail.retry(id, mailId);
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

package io.staffos.app.web;

import io.staffos.agent.AgentService;
import io.staffos.agent.ReportPeriod;
import io.staffos.app.store.JdbcReportStore;
import io.staffos.app.store.MailQueue;
import io.staffos.app.store.ReportRecipients;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.monitor.Channel;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.scheduler.Delivery;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportSchedule.Basis;
import io.staffos.scheduler.ReportScheduler;
import io.staffos.semantic.service.SemanticRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Report subscriptions. A schedule computes one report per recipient with that recipient's
 * permissions, or, when its creator chose so, one with the creator's for everybody.
 */
@RestController
@RequestMapping("/api/v1/schedules")
public class ScheduleController {
    /** One run can queue a message per member and channel, so this covers more than the last run. */
    private static final int MAX_MESSAGES = 500;

    private static final String RECIPIENT = "recipient";
    private static final String OWNER = "owner";

    private final ReportScheduler scheduler;
    private final Clock clock;

    private final AgentService agent;
    private final MailQueue mail;
    private final io.staffos.app.store.ReportReviews reviews;
    private final ReportRecipients targets;
    private final JdbcReportStore reports;
    private final PermissionEngine permissions;
    private final SemanticRepository semantics;

    public ScheduleController(
            ReportScheduler scheduler,
            Clock clock,
            AgentService agent,
            MailQueue mail,
            io.staffos.app.store.ReportReviews reviews,
            ReportRecipients targets,
            JdbcReportStore reports,
            PermissionEngine permissions,
            SemanticRepository semantics) {
        this.permissions = permissions;
        this.semantics = semantics;
        this.targets = targets;
        this.reports = reports;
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
     * @param variables plan variables: metrics, dimensions, template, title, period (day, week when
     *     absent, or month) and hold (false to send on time even when the data is late)
     * @param recipients e-mail addresses, when e-mail is selected
     * @param channels email, wecom, dingtalk, feishu or webhook; e-mail when absent
     * @param members users who get the report; on the owner's permissions, only those who get the
     *     enterprise messages
     * @param basis whose permissions the numbers use: recipient (when absent) or owner
     */
    public record NewSchedule(
            @NotBlank String name,
            @NotBlank String skill,
            @NotBlank String cron,
            String zone,
            Map<String, Object> variables,
            List<String> recipients,
            @Nullable List<String> channels,
            @Nullable List<String> members,
            @Nullable String basis) {}

    /**
     * What the deployment allows.
     *
     * @param push reports can go to enterprise channels: the address for in-app links is configured
     */
    public record ScheduleOptions(boolean push) {}

    /**
     * A delivered report in full.
     *
     * @param id id, as in the link of an enterprise message
     * @param title title
     * @param owner whose permissions it was computed with
     * @param firedAt the run
     * @param credibility review credibility
     * @param body full text
     */
    public record ReportView(
            String id,
            String title,
            String owner,
            Instant firedAt,
            String credibility,
            String body) {}

    /**
     * A schedule as listed.
     *
     * @param id id
     * @param name name
     * @param skill skill
     * @param cron cron
     * @param next next fire time
     * @param owner owner user id
     * @param enabled whether it runs on schedule
     * @param variables plan variables
     * @param recipients e-mail addresses
     * @param channels where the report goes
     * @param members users who get the report, or the enterprise messages about the owner's
     * @param basis whose permissions the numbers use: recipient or owner
     * @param unapproved addresses that wait for an administrator; it does not run until then
     * @param canApprove whether the caller may approve them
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
            List<String> recipients,
            List<String> channels,
            List<String> members,
            String basis,
            List<String> unapproved,
            boolean canApprove) {}

    private ScheduleView view(ReportSchedule s) {
        return new ScheduleView(
                s.id(),
                s.name(),
                s.skill(),
                s.cron(),
                scheduler.next(s).toInstant().toString(),
                s.owner().userId(),
                s.enabled(),
                s.variables(),
                s.recipients(),
                s.channels().stream().map(ScheduleController::name).toList(),
                s.members(),
                s.perRecipient() ? RECIPIENT : OWNER,
                s.unapproved(),
                !s.unapproved().isEmpty() && CurrentScope.get().isAdmin());
    }

    private static String name(Channel channel) {
        return channel.name().toLowerCase(Locale.ROOT);
    }

    @GetMapping("/options")
    public ScheduleOptions scheduleOptions() {
        return new ScheduleOptions(targets.pushReady());
    }

    @GetMapping
    public List<ScheduleView> list() {
        Scope scope = CurrentScope.get();
        return scheduler.schedules().stream()
                .filter(s -> s.owner().tenant().equals(scope.tenant()))
                .filter(s -> scope.isAdmin() || s.owner().userId().equals(scope.userId()))
                .map(this::view)
                .toList();
    }

    @Audited("schedule.create")
    @PostMapping
    public ScheduleView create(@RequestBody @Valid NewSchedule req) {
        // the identity, not the effective scope: grants are added again at every run
        Scope scope = CurrentScope.identity();
        if (!io.staffos.monitor.MonitorService.canCreate(CurrentScope.get())) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "查看者不能新建报告");
        }
        if (!"weekly-business-report".equals(req.skill()) || req.name().length() > 100) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请检查报告名称或类型");
        }
        Basis basis = basis(req.basis());
        var to =
                targets.check(
                        scope.tenant(), basis, req.channels(), req.recipients(), req.members());
        var options = req.variables() == null ? Map.<String, Object>of() : req.variables();
        var requestOptions = new java.util.LinkedHashMap<>(options);
        requestOptions.putIfAbsent("title", req.name());
        var validated = agent.reportVariables(requestOptions, CurrentScope.get());
        Map<String, Object> vars = new java.util.LinkedHashMap<>();
        vars.put("metrics", validated.get("metrics"));
        vars.put("dimensions", validated.get("dimensions"));
        vars.put("template", options.getOrDefault("template", "detail"));
        vars.put("title", validated.get("title"));
        ReportPeriod period = ReportPeriod.of(options);
        if (period != ReportPeriod.WEEK) {
            vars.put("period", period.key());
        }
        // 数据没有更新时最多等 4 小时；接口可以传 false 关闭。
        if (!Boolean.FALSE.equals(options.get("hold"))) {
            vars.put("hold", true);
        }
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
                                to.emails(),
                                true,
                                clock.instant(),
                                to.channels(),
                                to.members(),
                                basis,
                                CurrentScope.get().isAdmin() ? List.of() : to.external()));
        return view(s);
    }

    private static Basis basis(@Nullable String name) {
        if (name == null || RECIPIENT.equals(name)) {
            return Basis.RECIPIENT;
        }
        if (OWNER.equals(name)) {
            return Basis.OWNER;
        }
        throw new BiException(ErrorCode.INVALID_REQUEST, "请选择按谁的数据权限生成报告");
    }

    /** Switches a schedule to the recipients' own permissions. There is no way back. */
    @Audited("schedule.basis")
    @PostMapping("/{id}/per-recipient")
    public ScheduleView perRecipient(@PathVariable String id) {
        ReportSchedule s = own(id);
        if (!s.perRecipient()) {
            var to =
                    targets.check(
                            s.owner().tenant(),
                            Basis.RECIPIENT,
                            s.channels().stream().map(ScheduleController::name).toList(),
                            s.recipients(),
                            s.members());
            s = s.forEach(to.members());
            scheduler.update(s);
        }
        return view(s);
    }

    /** Lets a schedule send its owner's data to addresses that belong to no account. */
    @Audited("schedule.approve")
    @PostMapping("/{id}/approve")
    public ScheduleView approve(@PathVariable String id) {
        ReportSchedule s = own(id);
        if (!CurrentScope.get().isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可批准站外收件邮箱");
        }
        if (!s.unapproved().isEmpty()) {
            scheduler.approve(s);
        }
        return view(s.approved());
    }

    /**
     * The full report. One computed with the owner's permissions is for the owner, the tenant's
     * admins and the schedule's members. A recipient's own is for that recipient and the admins; a
     * link to somebody else's opens the caller's own from the same run, if there is one.
     */
    @GetMapping("/reports/{id}")
    public ReportView scheduleReport(@PathVariable String id) {
        Scope scope = CurrentScope.get();
        var report = reports.report(id).orElseThrow(ScheduleController::noReport);
        String plan = report.plan();
        ReportSchedule s =
                scheduler.schedules().stream()
                        .filter(x -> x.id().equals(plan))
                        .filter(x -> x.owner().tenant().equals(scope.tenant()))
                        .findFirst()
                        .orElseThrow(ScheduleController::noReport);
        String user = scope.userId();
        String basis = report.recipient();
        if (basis == null) {
            basis = s.owner().userId();
            // Members of a schedule that has moved to their own permissions no longer read the
            // owner's.
            boolean member = !s.perRecipient() && s.members().contains(user);
            if (!scope.isAdmin() && !basis.equals(user) && !member) {
                throw noReport();
            }
        } else if (!basis.equals(user) && !scope.isAdmin()) {
            report = reports.ownReport(report, user).orElseThrow(ScheduleController::noReport);
            basis = user;
        }
        String access = report.outcome().access();
        if (basis.equals(user)
                && access != null
                && !access.equals(permissions.fingerprint(semantics.current(scope), scope))) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED,
                    "你的数据权限在报告生成后有调整，旧内容不再显示。下次运行会按当前权限生成，也可以请创建者立即运行。");
        }
        return new ReportView(
                report.id(),
                report.outcome().title(),
                basis,
                report.firedAt(),
                report.outcome().credibility(),
                report.outcome().body());
    }

    private static BiException noReport() {
        return new BiException(ErrorCode.NOT_FOUND, "报告不存在、已删除或无权查看");
    }

    public record Decision(
            @jakarta.validation.constraints.NotNull Boolean approve, @NotBlank String note) {}

    @GetMapping("/reviews")
    public List<io.staffos.app.store.ReportReviews.Item> reviews() {
        return reviews.list(CurrentScope.get());
    }

    @PostMapping("/reviews/{id}")
    @Audited("schedule.review")
    public Map<String, String> review(
            @PathVariable String id, @RequestBody @Valid Decision request) {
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
        return mail.history(id, MAX_MESSAGES);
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

    private ReportSchedule own(String id) {
        Scope scope = CurrentScope.get();
        ReportSchedule s =
                scheduler.schedules().stream()
                        .filter(x -> x.id().equals(id))
                        .findFirst()
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "No schedule " + id));
        if (!s.owner().tenant().equals(scope.tenant())
                || (!scope.isAdmin() && !s.owner().userId().equals(scope.userId()))) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED, "Schedule " + id + " belongs to another user");
        }
        return s;
    }
}

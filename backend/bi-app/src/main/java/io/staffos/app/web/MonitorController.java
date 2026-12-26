package io.staffos.app.web;

import io.staffos.app.intelligence.AnswerReuse;
import io.staffos.app.intelligence.AutomationAdmissions;
import io.staffos.app.intelligence.AutomationAdmissions.Capability;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.monitor.MonitorCodec;
import io.staffos.monitor.MonitorCodec.Named;
import io.staffos.monitor.MonitorItem;
import io.staffos.monitor.MonitorRun;
import io.staffos.monitor.MonitorService;
import io.staffos.monitor.MonitorService.ItemView;
import io.staffos.monitor.MonitorService.Recipient;
import io.staffos.monitor.MonitorService.Trial;
import io.staffos.monitor.MonitorSpec;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Subscriptions and alert rules. Bodies are read as text and parsed by the monitor codec, so the
 * rules for a spec are the same here, in storage and in tests.
 */
@RestController
@RequestMapping("/api/v1/monitor")
public class MonitorController {
    private final AnswerReuse reuse;
    private final MonitorService service;
    private final MonitorCodec codec;

    private final io.staffos.app.store.MailQueue mail;

    private final AutomationAdmissions admissions;
    private final int analysesPerDay;

    public MonitorController(
            AnswerReuse reuse,
            MonitorService service,
            MonitorCodec codec,
            io.staffos.app.store.MailQueue mail,
            AutomationAdmissions admissions,
            @Value("${bi.alerts.analyses-per-day:5}") int analysesPerDay) {
        this.mail = mail;
        this.admissions = admissions;
        this.analysesPerDay = analysesPerDay;
        this.reuse = reuse;
        this.service = service;
        this.codec = codec;
    }

    /**
     * What the caller may do.
     *
     * @param canCreate the caller may create subscriptions and alerts
     * @param analyzeByDefault a new alert rule starts with the automatic analysis turned on
     */
    public record MonitorCapabilities(boolean canCreate, boolean analyzeByDefault) {}

    /**
     * A subscription or alert rule as the UI shows it.
     *
     * @param id id
     * @param kind SUBSCRIPTION or ALERT
     * @param name name
     * @param owner who created it
     * @param spec what it does, in the request format
     * @param enabled whether it runs on schedule
     * @param pausedReason why it was paused automatically, if it was
     * @param failures failed runs in a row
     * @param cadence when it runs, as it reads
     * @param next next scheduled run, or null when paused
     * @param target dashboard title, or metric and split
     * @param condition the alert condition as it reads
     * @param last the latest run
     * @param canEdit whether the caller may change it
     * @param updatedAt last change
     * @param version for optimistic updates
     * @param waiting why a due run is being held until its data is updated, or null
     */
    public record MonitorItemView(
            String id,
            MonitorItem.Kind kind,
            String name,
            String owner,
            JsonNode spec,
            boolean enabled,
            @Nullable String pausedReason,
            int failures,
            String cadence,
            @Nullable Instant next,
            String target,
            @Nullable String condition,
            @Nullable MonitorRun last,
            boolean canEdit,
            Instant updatedAt,
            long version,
            @Nullable String waiting) {}

    /**
     * Pause or resume.
     *
     * @param enabled true to resume
     */
    public record EnabledRequest(boolean enabled) {}

    @GetMapping("/capabilities")
    public MonitorCapabilities monitorCapabilities() {
        Scope scope = CurrentScope.get();
        return new MonitorCapabilities(
                MonitorService.canCreate(scope),
                analysesPerDay > 0
                        && admissions.enabled(scope.tenant(), Capability.ALERT_ANALYSIS));
    }

    @GetMapping("/recipients")
    public List<Recipient> listRecipients() {
        return service.recipients(CurrentScope.get());
    }

    @GetMapping("/items")
    public List<MonitorItemView> listMonitorItems(
            @RequestParam(required = false) MonitorItem.@Nullable Kind kind) {
        return service.list(CurrentScope.get(), kind).stream().map(this::view).toList();
    }

    @GetMapping("/items/{id}")
    public MonitorItemView getMonitorItem(@PathVariable String id) {
        return view(service.get(CurrentScope.get(), id));
    }

    @PostMapping(path = "/subscriptions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Audited("subscription.create")
    public MonitorItemView createSubscription(@RequestBody String body) {
        Named n = codec.named(body);
        requireKind(n.spec(), MonitorItem.Kind.SUBSCRIPTION);
        return view(service.create(CurrentScope.get(), n.name(), n.spec()));
    }

    @PostMapping(path = "/alerts", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Audited("alert.create")
    public MonitorItemView createAlert(
            @RequestBody String body,
            @RequestHeader(value = "X-BI-Reuse-Preview", required = false)
                    @Nullable String preview) {
        Named n = codec.named(body);
        requireKind(n.spec(), MonitorItem.Kind.ALERT);
        if (preview != null) {
            return view(
                    reuse.createAlert(CurrentScope.get(), preview, n.name(), (AlertSpec) n.spec()));
        }
        return view(service.create(CurrentScope.get(), n.name(), n.spec()));
    }

    @PostMapping(path = "/alerts/try", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Trial tryAlert(
            @RequestBody String body,
            @RequestHeader(value = "X-BI-Reuse-Preview", required = false)
                    @Nullable String preview) {
        MonitorSpec spec = codec.read(body);
        if (!(spec instanceof AlertSpec a)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "只有告警规则可以试运行");
        }
        if (preview != null) {
            reuse.verifyTrial(CurrentScope.get(), preview, a);
        }
        return service.tryAlert(CurrentScope.get(), a);
    }

    @PutMapping(path = "/items/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Audited("monitor.update")
    public MonitorItemView updateMonitorItem(
            @PathVariable String id, @RequestParam long version, @RequestBody String body) {
        Named n = codec.named(body);
        return view(service.update(CurrentScope.get(), id, version, n.name(), n.spec()));
    }

    @DeleteMapping("/items/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("monitor.delete")
    public void deleteMonitorItem(@PathVariable String id) {
        service.delete(CurrentScope.get(), id);
    }

    @PutMapping("/items/{id}/enabled")
    @Audited("monitor.enable")
    public MonitorItemView setMonitorItemEnabled(
            @PathVariable String id, @RequestBody EnabledRequest request) {
        return view(service.setEnabled(CurrentScope.get(), id, request.enabled()));
    }

    @PostMapping("/items/{id}/run")
    @Audited("monitor.run")
    public MonitorRun runMonitorItem(@PathVariable String id) {
        return service.runNow(CurrentScope.get(), id);
    }

    @GetMapping("/items/{id}/mail")
    public List<io.staffos.app.store.MailQueue.Status> monitorMail(@PathVariable String id) {
        service.get(CurrentScope.get(), id);
        return mail.history(id);
    }

    @PostMapping("/items/{id}/mail/{messageId}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("monitor.mail.retry")
    public void retryMonitorMail(@PathVariable String id, @PathVariable long messageId) {
        service.get(CurrentScope.get(), id);
        mail.retry(id, messageId);
    }

    @GetMapping("/items/{id}/runs")
    public List<MonitorRun> listMonitorRuns(@PathVariable String id) {
        return service.runs(CurrentScope.get(), id);
    }

    private static void requireKind(MonitorSpec spec, MonitorItem.Kind kind) {
        boolean alert = spec instanceof AlertSpec;
        if (alert != (kind == MonitorItem.Kind.ALERT)) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST,
                    kind == MonitorItem.Kind.ALERT ? "这里只能新建告警规则" : "这里只能新建订阅");
        }
    }

    private MonitorItemView view(ItemView v) {
        MonitorItem i = v.item();
        return new MonitorItemView(
                i.id(),
                v.kind(),
                i.name(),
                i.owner(),
                codec.tree(i.spec()),
                i.enabled(),
                i.pausedReason(),
                i.failures(),
                v.cadence(),
                v.next(),
                v.target(),
                v.condition(),
                v.last(),
                v.canEdit(),
                i.updatedAt(),
                i.version(),
                v.waiting());
    }
}

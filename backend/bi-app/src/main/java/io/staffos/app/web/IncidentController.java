package io.staffos.app.web;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.monitor.AlertIncident;
import io.staffos.monitor.AlertIncident.Handling;
import io.staffos.monitor.AlertIncident.Status;
import io.staffos.monitor.AlertIncidents;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own alert anomalies; nobody sees or handles another person's. */
@RestController
@RequestMapping("/api/v1/monitor/incidents")
public class IncidentController {
    private final AlertIncidents incidents;

    public IncidentController(AlertIncidents incidents) {
        this.incidents = incidents;
    }

    /**
     * An anomaly as the UI shows it.
     *
     * @param id id
     * @param itemId the alert rule
     * @param rule the rule's name
     * @param subject what is abnormal, e.g. 华东 GMV
     * @param grain the period the rule checks: day, week or month
     * @param status whether it goes on
     * @param handling what the caller does about it
     * @param note the caller's note
     * @param started first day of the first period found
     * @param latest first day of the last period found
     * @param periods periods found
     * @param figure the last figure found
     * @param recovered first day of the period that was normal again
     * @param updatedAt last change
     */
    public record IncidentView(
            String id,
            String itemId,
            String rule,
            String subject,
            String grain,
            Status status,
            Handling handling,
            @Nullable String note,
            LocalDate started,
            LocalDate latest,
            int periods,
            String figure,
            @Nullable LocalDate recovered,
            Instant updatedAt) {}

    /**
     * What the caller does about an anomaly.
     *
     * @param handling the new state
     * @param note replaces the note; empty removes it
     */
    public record HandlingRequest(@Nullable Handling handling, @Nullable String note) {}

    @GetMapping
    public List<IncidentView> listIncidents() {
        return incidents.list(CurrentScope.get()).stream().map(IncidentController::view).toList();
    }

    @PutMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("alert.incident")
    public void handleIncident(@PathVariable String id, @RequestBody HandlingRequest request) {
        Handling how = request.handling();
        if (how == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择处理状态");
        }
        incidents.handle(CurrentScope.get(), id, how, request.note());
    }

    private static IncidentView view(AlertIncidents.View v) {
        AlertIncident i = v.incident();
        return new IncidentView(
                i.id(),
                i.itemId(),
                v.rule(),
                i.subject(),
                v.grain().name().toLowerCase(java.util.Locale.ROOT),
                i.status(),
                i.handling(),
                i.note(),
                i.started(),
                i.latest(),
                i.periods(),
                i.figure(),
                i.recovered(),
                i.updatedAt());
    }
}

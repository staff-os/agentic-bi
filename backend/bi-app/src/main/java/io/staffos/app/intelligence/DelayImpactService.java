package io.staffos.app.intelligence;

import io.staffos.app.intelligence.ImpactService.ImpactItem;
import io.staffos.app.intelligence.ImpactService.ImpactTarget;
import io.staffos.common.Scope;
import io.staffos.freshness.FreshnessService;
import io.staffos.freshness.FreshnessService.DatasetFreshness;
import io.staffos.monitor.MonitorService;
import io.staffos.monitor.MonitorService.ItemView;
import io.staffos.monitor.Readiness;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * What a late dataset affects: the metrics and published dashboards that read it, and the reports,
 * subscriptions and alerts still to run. References come from the impact graph, so only what the
 * caller may see is listed.
 */
@Service
public class DelayImpactService {
    private final ImpactService impact;
    private final FreshnessService freshness;
    private final MonitorService monitors;
    private final ReportScheduler reports;

    public DelayImpactService(
            ImpactService impact,
            FreshnessService freshness,
            MonitorService monitors,
            ReportScheduler reports) {
        this.impact = impact;
        this.freshness = freshness;
        this.monitors = monitors;
        this.reports = reports;
    }

    /** What a run does when its data is still late at its time. */
    public enum WhenLate {
        /** Runs on time with the data there is. */
        SEND,
        /** Waits, then runs with a note that the data may be old. */
        WAIT_THEN_SEND,
        /** Waits, then leaves this run out. */
        WAIT_THEN_SKIP
    }

    /** An affected metric or dashboard. */
    public record Affected(String key, String name) {}

    /**
     * A run still to come.
     *
     * @param kind schedule, subscription or alert
     * @param next when it is due; in the past while it waits for its data
     * @param whenLate what happens when the data is still late then
     * @param waitUntil the latest it waits, or null when it does not wait
     */
    public record PendingRun(
            String kind,
            String id,
            String name,
            String owner,
            Instant next,
            WhenLate whenLate,
            @Nullable Instant waitUntil) {}

    /**
     * What a dataset's delay affects.
     *
     * @param complete false when some references could not be followed
     * @param runs enabled runs, the next one first
     */
    public record DelayImpact(
            DatasetFreshness dataset,
            boolean complete,
            List<Affected> metrics,
            List<Affected> dashboards,
            List<PendingRun> runs,
            ImpactService.ImpactNetwork pendingGraph) {}

    public DelayImpact of(Scope scope, String dataset) {
        DatasetFreshness state = freshness.get(scope.tenant(), dataset);
        var preview = impact.preview(scope, new ImpactTarget("dataset", dataset, 0));
        List<PendingRun> runs = new ArrayList<>();
        Set<String> watched = keys(preview.items(), "subscription");
        watched.addAll(keys(preview.items(), "alert"));
        for (ItemView v : monitors.list(scope, null)) {
            Instant next = v.next();
            if (next != null && watched.contains(v.item().id())) {
                runs.add(run(v, next));
            }
        }
        Set<String> scheduled = keys(preview.items(), "schedule");
        for (ReportSchedule s : reports.schedules()) {
            if (scheduled.contains(s.id()) && s.enabled() && s.unapproved().isEmpty()) {
                runs.add(run(s, reports.next(s).toInstant()));
            }
        }
        runs.sort(Comparator.comparing(PendingRun::next).thenComparing(PendingRun::id));
        return new DelayImpact(
                state,
                preview.complete(),
                affected(preview.items(), "metric"),
                affected(preview.items(), "dashboard"),
                List.copyOf(runs),
                LineageService.endingAt(
                        preview.currentGraph(),
                        runs.stream()
                                .map(r ->
                                        new io.staffos.semantic.graph.GraphRef(r.kind(), r.id())
                                                .id())
                                .collect(java.util.stream.Collectors.toSet())));
    }

    private static PendingRun run(ItemView v, Instant next) {
        Readiness r = v.item().spec().readiness();
        WhenLate late =
                !r.hold()
                        ? WhenLate.SEND
                        : r.onTimeout() == Readiness.OnTimeout.SKIP
                                ? WhenLate.WAIT_THEN_SKIP
                                : WhenLate.WAIT_THEN_SEND;
        return new PendingRun(
                v.item().kind().name().toLowerCase(java.util.Locale.ROOT),
                v.item().id(),
                v.item().name(),
                v.item().owner(),
                next,
                late,
                r.hold() ? next.plus(Duration.ofHours(r.maxHours())) : null);
    }

    private static PendingRun run(ReportSchedule s, Instant next) {
        return new PendingRun(
                "schedule",
                s.id(),
                s.name(),
                s.owner().userId(),
                next,
                s.holds() ? WhenLate.WAIT_THEN_SEND : WhenLate.SEND,
                s.holds() ? next.plus(ReportScheduler.HOLD) : null);
    }

    private static Set<String> keys(List<ImpactItem> items, String kind) {
        return items.stream()
                .filter(i -> i.kind().equals(kind))
                .map(ImpactItem::key)
                .collect(Collectors.toSet());
    }

    private static List<Affected> affected(List<ImpactItem> items, String kind) {
        return items.stream()
                .filter(i -> i.kind().equals(kind))
                .map(i -> new Affected(i.key(), i.name()))
                .sorted(Comparator.comparing(Affected::name).thenComparing(Affected::key))
                .toList();
    }
}

package io.staffos.monitor;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserProfile;
import io.staffos.monitor.AlertEvaluator.Check;
import io.staffos.monitor.AlertEvaluator.Outcome;
import io.staffos.monitor.AlertIncident.Handling;
import io.staffos.monitor.AlertIncident.Status;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Follows each recipient's anomalies from the first alert to the recovery. */
public final class AlertIncidents {
    static final int PAGE = 200;
    static final int MAX_NOTE = 200;

    private final IncidentStore store;
    private final MonitorStore items;
    private final Clock clock;

    public AlertIncidents(IncidentStore store, MonitorStore items, Clock clock) {
        this.store = store;
        this.items = items;
        this.clock = clock;
    }

    /**
     * An anomaly as listed.
     *
     * @param incident the anomaly
     * @param rule the rule's name
     * @param grain the period the rule checks
     */
    public record View(AlertIncident incident, String rule, Grain grain) {}

    // ------------------------------------------------------------------ the recipient

    public List<View> list(Scope s) {
        Map<String, MonitorItem> rules =
                items.list(s.tenant()).stream().collect(Collectors.toMap(MonitorItem::id, i -> i));
        List<View> out = new ArrayList<>();
        for (AlertIncident i : store.list(s.tenant(), s.userId(), PAGE)) {
            MonitorItem rule = rules.get(i.itemId());
            if (rule != null && rule.spec() instanceof AlertSpec spec) {
                out.add(new View(i, rule.name(), spec.grain()));
            }
        }
        return out;
    }

    /** Records what the caller does about one of their own anomalies. */
    public void handle(Scope s, String id, Handling how, @Nullable String note) {
        AlertIncident i =
                store.find(id)
                        .filter(x -> x.tenant().equals(s.tenant()) && x.user().equals(s.userId()))
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "异常记录不存在"));
        String text = note == null || note.isBlank() ? null : note.strip();
        if (text != null && text.length() > MAX_NOTE) {
            throw MonitorRules.invalid("note", "备注不能超过 " + MAX_NOTE + " 个字");
        }
        if (how == Handling.NEW && i.handling() != Handling.NEW) {
            throw MonitorRules.invalid("handling", "处理过的异常不能改回待确认");
        }
        store.handle(i.handled(how, text, clock.instant()));
    }

    // ------------------------------------------------------------------ checks

    /** The anomalies of one run of a rule. */
    Batch batch(MonitorItem rule) {
        return new Batch(rule, store.open(rule.id()));
    }

    final class Batch {
        private final MonitorItem rule;
        private final List<AlertIncident> open;

        private Batch(MonitorItem rule, List<AlertIncident> open) {
            this.rule = rule;
            this.open = open;
        }

        private @Nullable AlertIncident current(UserProfile p, @Nullable String member) {
            return open.stream()
                    .filter(i -> i.user().equals(p.userId()) && Objects.equals(i.member(), member))
                    .findFirst()
                    .orElse(null);
        }

        /** The anomaly a fired value belongs to: the one going on, or a new one. */
        AlertIncident fired(UserProfile p, Outcome o, Check c) {
            Instant now = clock.instant();
            String figure = Values.cell(c.value(), o.metric());
            AlertIncident known = current(p, c.member());
            if (known != null) {
                AlertIncident next = known.again(o.start(), figure, now);
                store.progress(next);
                return next;
            }
            AlertIncident fresh =
                    new AlertIncident(
                            Ids.newId("inc"),
                            rule.tenant(),
                            rule.id(),
                            p.userId(),
                            c.member(),
                            (c.member() == null ? "" : c.member() + " ") + o.metric().label(),
                            Status.OPEN,
                            Handling.NEW,
                            null,
                            o.start(),
                            o.start(),
                            1,
                            figure,
                            null,
                            false,
                            now,
                            now);
            store.insert(fresh);
            return fresh;
        }

        void analyzed(AlertIncident i) {
            store.progress(i.withAnalysis());
        }

        /**
         * The person's anomalies that this check found normal again. A value that is missing or could
         * not be judged changes nothing.
         */
        List<AlertIncident> recovered(UserProfile p, Outcome o) {
            List<AlertIncident> out = new ArrayList<>();
            for (Check c : o.checks()) {
                AlertIncident known = c.fired() || !c.settled() ? null : current(p, c.member());
                if (known != null && !o.start().isBefore(known.latest())) {
                    AlertIncident over =
                            known.finished(Status.RECOVERED, o.start(), clock.instant());
                    store.progress(over);
                    out.add(over);
                }
            }
            return out;
        }
    }

    // ------------------------------------------------------------------ rule changes

    /** Stops following anomalies the changed rule no longer checks or no longer sends. */
    void changed(String itemId, AlertSpec before, AlertSpec after) {
        boolean same = checked(before).equals(checked(after));
        for (AlertIncident i : store.open(itemId)) {
            if (!same || !after.recipients().contains(i.user())) {
                store.progress(i.finished(Status.ENDED, null, clock.instant()));
            }
        }
    }

    private static List<Object> checked(AlertSpec a) {
        Function<@Nullable String, String> text = v -> v == null ? "" : v;
        return List.of(a.metric(), a.grain(), a.where(), text.apply(a.splitBy()), a.conditions());
    }

    void deleted(String itemId) {
        store.deleteOf(itemId);
    }

    void purge(Instant before) {
        store.purge(before);
    }
}

package io.staffos.monitor;

import io.staffos.analysis.SeriesAnalytics.Latest;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.directory.UserProfile;
import io.staffos.monitor.AlertEvaluator.Check;
import io.staffos.monitor.AlertEvaluator.Finding;
import io.staffos.monitor.AlertEvaluator.Outcome;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.monitor.MonitorRun.RecipientResult;
import io.staffos.monitor.MonitorRun.Status;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.query.compile.OutputColumn;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** Checks an alert rule for each recipient with their permissions and sends what fired. */
final class AlertRunner {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM-dd");

    private static final String UNJUDGED = "异常波动未判断";

    private final AlertEvaluator evaluator;
    private final Deliverer deliverer;
    private volatile @Nullable AlertAnalyses analyses;
    private volatile @Nullable AlertIncidents incidents;

    AlertRunner(AlertEvaluator evaluator, Deliverer deliverer) {
        this.evaluator = evaluator;
        this.deliverer = deliverer;
    }

    void use(AlertAnalyses automatic) {
        this.analyses = automatic;
    }

    void follow(AlertIncidents followed) {
        this.incidents = followed;
    }

    /** A saved change of a rule: anomalies it no longer checks are not followed any more. */
    void changed(MonitorItem was, MonitorSpec now) {
        AlertIncidents all = incidents;
        if (all != null
                && was.spec() instanceof AlertSpec before
                && now instanceof AlertSpec after) {
            all.changed(was.id(), before, after);
        }
    }

    void deleted(String itemId) {
        AlertIncidents all = incidents;
        if (all != null) {
            all.deleted(itemId);
        }
    }

    void purge(java.time.Instant before) {
        AlertAnalyses automatic = analyses;
        if (automatic != null) {
            automatic.purge(before);
        }
        AlertIncidents all = incidents;
        if (all != null) {
            all.purge(before);
        }
    }

    /**
     * Runs a rule.
     *
     * @param late whether the data may be incomplete; figures are sent with a warning, but not
     *     analyzed, and they neither start nor end an anomaly
     */
    RunOutcome run(
            MonitorItem item,
            Function<String, UserProfile> recipients,
            LocalDate today,
            List<MessageBlock> footer,
            boolean late) {
        Pass pass = new Pass(item, today, footer, late);
        List<RecipientResult> results = new ArrayList<>();
        for (String user : item.spec().recipients()) {
            try {
                results.add(pass.check(recipients.apply(user)));
            } catch (BiException e) {
                results.add(new RecipientResult(user, Status.SKIPPED, e.getMessage()));
            }
        }
        RunOutcome out = RunOutcome.of(results, true);
        String summary = out.summary();
        if (pass.recovered > 0) {
            summary += "，恢复 " + pass.recovered + " 项";
        }
        if (out.status() == Status.QUIET
                && results.stream()
                        .map(RecipientResult::note)
                        .anyMatch(AlertRunner::notesUnjudged)) {
            summary += "，" + UNJUDGED;
        }
        return new RunOutcome(out.status(), summary, out.results());
    }

    private static boolean notesUnjudged(@Nullable String note) {
        return note != null && note.contains(UNJUDGED);
    }

    /** One run of a rule over its recipients. */
    private final class Pass {
        private final MonitorItem item;
        private final AlertSpec spec;
        private final LocalDate today;
        private final List<MessageBlock> footer;
        private final AlertAnalyses.@Nullable Batch analysis;
        private final AlertIncidents.@Nullable Batch followed;
        private int recovered;

        Pass(MonitorItem item, LocalDate today, List<MessageBlock> footer, boolean late) {
            this.item = item;
            this.spec = (AlertSpec) item.spec();
            this.today = today;
            this.footer = footer;
            AlertAnalyses automatic = analyses;
            this.analysis = automatic == null ? null : automatic.batch(spec, late);
            AlertIncidents all = incidents;
            this.followed = all == null || late ? null : all.batch(item);
        }

        RecipientResult check(UserProfile p) {
            Outcome o;
            try {
                o = evaluator.evaluate(spec, p.scope(), today);
            } catch (BiException e) {
                if (e.code() == ErrorCode.PERMISSION_DENIED) {
                    return new RecipientResult(p.userId(), Status.SKIPPED, "无权查看该指标");
                }
                return new RecipientResult(p.userId(), Status.FAILED, e.getMessage());
            } catch (RuntimeException e) {
                return new RecipientResult(p.userId(), Status.FAILED, "检查失败");
            }
            List<String> notes = new ArrayList<>();
            List<Check> fired = o.fired();
            if (!fired.isEmpty()) {
                notes.add(String.join("、", fired.stream().map(c -> alert(p, o, c)).toList()));
            }
            // 脱敏后的取值可能重名，无法判断是不是同一处异常。
            if (followed != null && !o.masked() && !o.held()) {
                for (AlertIncident over : followed.recovered(p, o)) {
                    notes.add(recovery(p, o, over));
                }
            }
            var checkStatus = o.quality();
            if (checkStatus != null && checkStatus.needsAttention()) {
                notes.add(checkStatus.note());
            }
            String unjudged = unjudged(o);
            if (unjudged != null) {
                notes.add(unjudged);
            }
            return new RecipientResult(
                    p.userId(),
                    fired.isEmpty() ? Status.QUIET : Status.TRIGGERED,
                    notes.isEmpty() ? null : String.join("；", notes));
        }

        /** Sends one fired value and says it for the run record. */
        private String alert(UserProfile p, Outcome o, Check c) {
            AlertIncident incident =
                    followed == null || o.masked()
                            ? null
                            : o.held() ? followed.current(p, c.member()) : followed.fired(p, o, c);
            String said = describe(spec, o.metric(), c);
            if (incident != null && incident.handling() == AlertIncident.Handling.CLOSED) {
                return said + "（已关闭，不再提醒）";
            }
            List<MessageBlock> more = new ArrayList<>();
            List<MessageAction> actions = new ArrayList<>();
            if (incident != null) {
                if (incident.periods() > 1) {
                    more.add(MessageBlock.text(null, lasting(incident)));
                }
                actions.add(new MessageAction("open_incident", "跟踪处理", incident.id()));
            }
            AlertAnalyses.Explained why = why(p, o, c, incident);
            if (why != null) {
                more.add(MessageBlock.text(AlertAnalyses.TITLE, why.text()));
                if (why.rated() != null) {
                    actions.add(new MessageAction("rate_analysis", "评价自动分析", why.rated()));
                }
            }
            more.addAll(footer);
            MessageBody body = body(item, spec, o, c);
            actions.addAll(0, body.actions());
            String member = c.member() == null ? "*" : c.member();
            deliverer.deliver(
                    p,
                    spec.channels(),
                    InboxMessage.Kind.ALERT,
                    item.id(),
                    "alert:" + item.id() + ":" + o.start() + ":" + member,
                    title("【告警】", c.member()),
                    new MessageBody(joined(body.blocks(), more), actions));
            return said;
        }

        private AlertAnalyses.@Nullable Explained why(
                UserProfile p, Outcome o, Check c, @Nullable AlertIncident incident) {
            if (analysis == null || !spec.analyze() || o.held()) {
                return null;
            }
            if (incident != null && incident.analyzed() && o.start().isAfter(incident.started())) {
                return new AlertAnalyses.Explained("这次异常已自动分析过，结论见之前的提醒，本次不重复分析。", true, null);
            }
            AlertAnalyses.Explained e = analysis.explain(p, o, c);
            if (incident != null && followed != null && e.done()) {
                followed.analyzed(incident);
            }
            return e;
        }

        /** Tells the person once that an anomaly is over, unless they closed it. */
        private String recovery(UserProfile p, Outcome o, AlertIncident over) {
            recovered++;
            String who = over.member() == null ? o.metric().label() : over.member();
            if (over.handling() == AlertIncident.Handling.CLOSED) {
                return who + "已恢复（已关闭，未提醒）";
            }
            String value =
                    o.checks().stream()
                            .filter(c -> java.util.Objects.equals(c.member(), over.member()))
                            .map(c -> Values.cell(c.value(), o.metric()))
                            .findFirst()
                            .orElse("");
            deliverer.deliver(
                    p,
                    spec.channels(),
                    InboxMessage.Kind.ALERT,
                    item.id(),
                    "recovered:" + over.id(),
                    title("【恢复】", over.member()),
                    new MessageBody(
                            joined(
                                    List.of(
                                            MessageBlock.kpi(
                                                    period(spec, o) + over.subject(), value),
                                            MessageBlock.text(null, "已不再满足告警条件。" + lasting(over))),
                                    footer),
                            List.of(new MessageAction("open_incident", "查看异常记录", over.id()))));
            return who + "已恢复";
        }

        private String title(String head, @Nullable String member) {
            return head + item.name() + (member == null ? "" : " · " + member);
        }

        private String lasting(AlertIncident i) {
            return "这次异常自 "
                    + i.started()
                    + " 起，共触发 "
                    + i.periods()
                    + " "
                    + spec.grain().history().unit()
                    + "。";
        }
    }

    /** {@code 异常波动未判断：华东、华南（历史数据不足，…）}, or null when everything was judged. */
    private static @Nullable String unjudged(Outcome o) {
        Map<String, List<String>> why = new LinkedHashMap<>();
        for (Check c : o.checks()) {
            String reason = c.unjudged();
            if (reason != null) {
                why.computeIfAbsent(reason, k -> new ArrayList<>())
                        .add(c.member() == null ? "" : c.member());
            }
        }
        if (why.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        why.forEach((reason, members) -> {
            String who = String.join("、", members);
            parts.add(who.isEmpty() ? reason : who + "（" + reason + "）");
        });
        return UNJUDGED + "：" + String.join("；", parts);
    }

    private static List<MessageBlock> joined(List<MessageBlock> blocks, List<MessageBlock> more) {
        List<MessageBlock> out = new ArrayList<>(blocks);
        out.addAll(more);
        return out;
    }

    /** {@code 上周（12-07 ~ 12-13）}. */
    private static String period(AlertSpec spec, Outcome o) {
        return spec.grain().phrase()
                + "（"
                + (o.start().equals(o.end())
                        ? DAY.format(o.start())
                        : DAY.format(o.start()) + " ~ " + DAY.format(o.end()))
                + "）";
    }

    /** The message of one fired value. */
    static MessageBody body(MonitorItem item, AlertSpec spec, Outcome o, Check c) {
        OutputColumn m = o.metric();
        String member = c.member() == null ? "" : c.member();
        List<MessageBlock> blocks = new ArrayList<>();
        blocks.add(
                MessageBlock.kpi(period(spec, o) + member + " " + m.label(), figure(spec, m, c)));
        var checkStatus = o.quality();
        if (checkStatus != null && checkStatus.needsAttention()) {
            blocks.add(MessageBlock.text("数据质量", checkStatus.note()));
        }
        ConditionGroup g = spec.conditions();
        if (g.single()) {
            blocks.add(MessageBlock.text(null, "条件：" + g.label(v -> Values.cell(v, m))));
        } else {
            blocks.add(MessageBlock.text(null, "条件：" + g.match().label()));
            for (Finding f : c.findings()) {
                String state = f.met() ? "已满足" : f.reason() == null ? "未满足" : "无法判断";
                blocks.add(MessageBlock.text(null, state + " · " + line(f, m)));
            }
        }
        return new MessageBody(
                blocks,
                List.of(
                        new MessageAction("ask", "分析原因", question(spec, m, c)),
                        new MessageAction("open_item", "查看告警规则", item.id())));
    }

    /** {@code 周环比下降超过 5%：-9.64%（对比期 ¥509.90万）}. */
    private static String line(Finding f, OutputColumn m) {
        String detail = f.detail(m);
        return f.condition().label(v -> Values.cell(v, m)) + (detail == null ? "" : "：" + detail);
    }

    /**
     * {@code ¥312.50万 · 周环比 -27.90%（对比期 ¥433.20万）}; rules with several conditions list their figures
     * below instead.
     */
    static String figure(AlertSpec spec, OutputColumn m, Check c) {
        String v = Values.cell(c.value(), m);
        if (!spec.conditions().single()) {
            return v;
        }
        Finding f = c.findings().get(0);
        String detail = f.detail(m);
        if (detail == null) {
            return v;
        }
        return v
                + " · "
                + (f.condition().kind() == Condition.Kind.CHANGE
                        ? Condition.compareLabel(f.condition().compare()) + " "
                        : "")
                + detail;
    }

    /** The question that starts an attribution analysis, e.g. {@code 为什么上周华东GMV下滑了}. */
    static String question(AlertSpec spec, OutputColumn m, Check c) {
        String head =
                "为什么" + spec.grain().phrase() + (c.member() == null ? "" : c.member()) + m.label();
        // The conditions that fired say which way it went; a change says it best.
        Finding change = c.met(Condition.Kind.CHANGE);
        if (change != null) {
            Double rate = change.rate();
            return head + (rate != null && rate < 0 ? "下滑了" : "上涨了");
        }
        Finding anomaly = c.met(Condition.Kind.ANOMALY);
        if (anomaly != null) {
            Latest latest = anomaly.latest();
            return head + (latest != null && latest.score() < 0 ? "下滑了" : "上涨了");
        }
        Finding threshold = c.met(Condition.Kind.THRESHOLD);
        String op = threshold == null ? null : threshold.condition().op();
        return head + (op != null && op.startsWith("<") ? "偏低" : "偏高");
    }

    /**
     * {@code 华东（-27.90%）} for the run record; with an anomaly or several conditions, the value and
     * every condition that held.
     */
    static String describe(AlertSpec spec, OutputColumn m, Check c) {
        String who = c.member() == null ? m.label() : c.member();
        String value = Values.cell(c.value(), m);
        if (!spec.conditions().single()) {
            return who
                    + "（"
                    + value
                    + "；"
                    + String.join("；", c.met().stream().map(f -> line(f, m)).toList())
                    + "）";
        }
        Finding f = c.findings().get(0);
        Double rate = f.rate();
        String what =
                switch (f.condition().kind()) {
                    case CHANGE -> rate == null ? value : Values.percent(rate);
                    case ANOMALY -> value + "，" + f.detail(m);
                    case THRESHOLD -> value;
                };
        return who + "（" + what + "）";
    }
}

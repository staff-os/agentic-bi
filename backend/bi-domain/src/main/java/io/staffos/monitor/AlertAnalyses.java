package io.staffos.monitor;

import io.staffos.common.BiException;
import io.staffos.common.Hashing;
import io.staffos.common.directory.UserProfile;
import io.staffos.monitor.AlertAnalyst.Request;
import io.staffos.monitor.AlertAnalyst.Result;
import io.staffos.monitor.AlertEvaluator.Check;
import io.staffos.monitor.AlertEvaluator.Finding;
import io.staffos.monitor.AlertEvaluator.Outcome;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * Adds an automatic analysis to alerts whose rule asks for one. Each person has a daily limit, one
 * run analyzes a limited number of values, and the same finding is analyzed once. Whatever goes
 * wrong here, the alert itself is still sent.
 */
final class AlertAnalyses {
    /** Values analyzed in one run of a rule, over all recipients. */
    static final int MAX_PER_RUN = 20;

    static final String TITLE = "自动分析";
    private static final String MANUAL = "可点击「分析原因」手动分析。";

    private final AlertAnalyst analyst;
    private final AnalysisLog log;
    private final int perDay;
    private final Clock clock;
    private final ZoneId zone;

    AlertAnalyses(AlertAnalyst analyst, AnalysisLog log, int perDay, Clock clock, ZoneId zone) {
        this.analyst = analyst;
        this.log = log;
        this.perDay = perDay;
        this.clock = clock;
        this.zone = zone;
    }

    /**
     * What the message says.
     *
     * @param done whether an analysis was made, now or before; otherwise a later check may try
     * @param rated the finding the recipient may rate, when there is a conclusion
     */
    record Explained(String text, boolean done, @Nullable String rated) {}

    private static Explained skipped(String text) {
        return new Explained(text, false, null);
    }

    private static Explained made(
            String text, AlertAnalyst.@Nullable State verdict, String finding) {
        return new Explained(text, true, verdict == AlertAnalyst.State.CONCLUDED ? finding : null);
    }

    void purge(java.time.Instant before) {
        log.purge(before);
    }

    /** The analyses of one run of a rule. */
    Batch batch(AlertSpec spec, boolean late) {
        return new Batch(spec, late);
    }

    final class Batch {
        private final AlertSpec spec;
        private final boolean late;
        private int used;

        private Batch(AlertSpec spec, boolean late) {
            this.spec = spec;
            this.late = late;
        }

        /** What the message says about why a value fired. */
        Explained explain(UserProfile person, Outcome o, Check c) {
            if (late) {
                return skipped("数据可能未更新，本次没有自动分析。");
            }
            if (o.masked()) {
                return skipped("拆分维度已脱敏，无法自动分析。");
            }
            Request request = request(spec, c);
            String finding = finding(request, o, c, person);
            var known = log.find(person.tenant(), person.userId(), finding);
            if (known.isPresent()) {
                String text = known.get().text();
                return text == null
                        ? skipped("同一异常正在分析，本次不重复执行。")
                        : made(text, known.get().verdict(), finding);
            }
            if (used >= MAX_PER_RUN) {
                return skipped("本次触发较多，没有逐一自动分析。" + MANUAL);
            }
            LocalDate day = LocalDate.ofInstant(clock.instant(), zone);
            if (!log.begin(
                    person.tenant(), person.userId(), finding, day, clock.instant(), perDay)) {
                return skipped("今天的自动分析已达上限（每人每天 " + perDay + " 次）。" + MANUAL);
            }
            used++;
            return analyze(request, person, finding);
        }

        private Explained analyze(Request request, UserProfile person, String finding) {
            String why;
            try {
                Result r = analyst.analyze(request, person.scope());
                String text = says(r);
                if (text != null) {
                    log.finish(person.tenant(), person.userId(), finding, r.state(), text);
                    return made(text, r.state(), finding);
                }
                why = "";
            } catch (BiException e) {
                why = "：" + e.getMessage();
            } catch (RuntimeException e) {
                why = "";
            }
            log.drop(person.tenant(), person.userId(), finding);
            return skipped("自动分析没有完成" + why + "。" + MANUAL);
        }
    }

    private static @Nullable String says(Result r) {
        String text = r.text();
        return switch (r.state()) {
            case CONCLUDED -> text;
            case FLAT -> text == null ? null : "没有得出原因：" + text + "。";
            case REJECTED -> "分析没有通过审查，未附结论。" + MANUAL;
            case FAILED -> null;
        };
    }

    /**
     * The question of a fired value: same filters, plus the split value, and what it moved against.
     */
    static Request request(AlertSpec spec, Check c) {
        Map<String, List<String>> where = new LinkedHashMap<>(spec.where());
        String split = spec.splitBy();
        if (split != null && c.member() != null) {
            where.put(split, List.of(c.member()));
        }
        Finding change = c.met(Condition.Kind.CHANGE);
        String compare = change == null ? null : change.condition().compare();
        return new Request(
                spec.metric(),
                spec.grain().relative(),
                compare == null ? spec.grain().usual() : compare,
                where);
    }

    /** The same metric, period, limits, value and permissions make the same finding, in any rule. */
    private static String finding(Request r, Outcome o, Check c, UserProfile person) {
        List<String> parts = new ArrayList<>();
        parts.add(r.metric());
        parts.add(o.start() + "~" + o.end());
        parts.add(r.compare());
        new TreeMap<>(r.where())
                .forEach((k, v) -> parts.add(k + "=" + v.stream().sorted().toList()));
        parts.add(String.valueOf(c.value()));
        parts.add(person.scope().permissionFingerprint());
        return Hashing.sha256(String.join("|", parts));
    }
}

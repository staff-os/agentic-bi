package io.staffos.query.result;

import io.staffos.common.Scope;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 收集一个工作线程内的实际取数范围。退出工具即清除，避免复用线程串用证据。 */
public final class QueryChecks implements AutoCloseable {
    private static final ThreadLocal<QueryChecks> ACTIVE = new ThreadLocal<>();
    private final @Nullable QueryChecks outer;
    private final List<Probe> probes = new ArrayList<>();

    private QueryChecks() {
        outer = ACTIVE.get();
        ACTIVE.set(this);
    }

    public static QueryChecks start() {
        return new QueryChecks();
    }

    /** 保存查询时的检查结论与重检所需的最少绑定。禁止保存在会话或发给模型。 */
    public record Probe(
            List<QualityLookup.Target> targets, String dataVersion, QueryQuality initial) {
        public Probe {
            targets = List.copyOf(targets);
        }
    }

    public static void observe(
            List<QualityLookup.Target> targets, String version, @Nullable QueryQuality result) {
        QueryChecks active = ACTIVE.get();
        if (active != null && result != null) {
            active.probes.add(new Probe(targets, version, result));
        }
    }

    public List<Probe> probes() {
        return List.copyOf(probes);
    }

    public static @Nullable QueryQuality initial(List<Probe> probes) {
        return QueryQuality.combine(probes.stream().map(Probe::initial).toList());
    }

    /** 交付前重读策略。取数时已暂停的步骤不能因策略放宽而直接恢复。 */
    public static @Nullable QueryQuality recheck(
            QualityLookup lookup, Scope scope, List<Probe> probes) {
        List<QueryQuality> checks = new ArrayList<>();
        for (Probe p : probes.stream().distinct().toList()) {
            QueryQuality fresh;
            try {
                fresh = lookup.assess(scope, p.targets(), p.dataVersion());
            } catch (RuntimeException e) {
                fresh = QueryQuality.unavailable();
            }
            checks.add(p.initial().held() || fresh == null ? p.initial() : fresh);
        }
        return QueryQuality.combine(checks);
    }

    @Override
    public void close() {
        if (outer == null) {
            ACTIVE.remove();
        } else {
            outer.probes.addAll(probes);
            ACTIVE.set(outer);
        }
    }
}

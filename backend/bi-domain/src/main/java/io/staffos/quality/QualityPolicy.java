package io.staffos.quality;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 严重度按检查项目设置。只在同一业务日有明确通过记录时解除之前的失败。 */
public record QualityPolicy(long rev, Mode mode, Map<String, Severity> severityByRule) {
    public enum Mode {
        NOTICE,
        HOLD_CRITICAL,
        REQUIRE_FULL
    }

    public enum Severity {
        WARNING,
        CRITICAL
    }

    public static final QualityPolicy DEFAULT = new QualityPolicy(0, Mode.NOTICE, Map.of());

    public QualityPolicy {
        severityByRule = Map.copyOf(severityByRule);
    }

    public static Set<String> ids(QualityRule rule) {
        var ids = new LinkedHashSet<String>();
        if (rule.rowChange() != null) {
            ids.add("rows");
        }
        rule.nulls().forEach(n -> ids.add("null:" + n.field()));
        if (!rule.keys().isEmpty()) {
            ids.add("keys");
        }
        return ids;
    }

    public static Set<String> unresolved(Set<String> previous, QualityResult result) {
        Set<String> open = new LinkedHashSet<>(previous);
        if (result.error() == null) {
            for (var f : result.findings()) {
                if (f.outcome() == QualityResult.Outcome.FAIL) {
                    open.add(f.id());
                }
                if (result.rows() > 0 && f.outcome() == QualityResult.Outcome.PASS) {
                    open.remove(f.id());
                }
            }
        }
        return open;
    }

    public boolean critical(Set<String> unresolved) {
        return unresolved.stream().anyMatch(key -> severityByRule.get(key) == Severity.CRITICAL);
    }
}

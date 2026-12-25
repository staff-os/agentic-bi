package io.staffos.agent.tool;

import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.BusinessEvent;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 判断业务事件是否与一次分析有关：时间重叠、调用者可见、涉及指标，并且不与筛选冲突。生成计划和召回事件共用同一套规则，避免计划里透露看不到的事件。 */
public final class EventMatcher {
    private final PermissionEngine permissions;
    private final TimeResolver time;

    public EventMatcher(PermissionEngine permissions, TimeResolver time) {
        this.permissions = permissions;
        this.time = time;
    }

    /**
     * 问题里的取值条件。
     *
     * @param filters 限定的取值
     * @param excluded 排除的取值
     */
    public record Conditions(
            Map<String, List<String>> filters, Map<String, List<String>> excluded) {
        static Conditions of(@Nullable FilterNode node) {
            Map<String, List<String>> filters = new LinkedHashMap<>();
            Map<String, List<String>> excluded = new LinkedHashMap<>();
            if (node != null) {
                for (FilterNode leaf : node.leaves()) {
                    Object v = leaf.value();
                    List<String> values = new ArrayList<>();
                    if (v instanceof List<?> l) {
                        l.forEach(x -> values.add(String.valueOf(x)));
                    } else {
                        values.add(String.valueOf(v));
                    }
                    boolean out = "ne".equals(leaf.op()) || "not_in".equals(leaf.op());
                    (out ? excluded : filters).put(String.valueOf(leaf.field()), values);
                }
            }
            return new Conditions(filters, excluded);
        }

        private boolean compatible(BusinessEvent e) {
            return filters.entrySet().stream()
                            .allMatch(f -> {
                                List<String> scoped = e.scope().get(f.getKey());
                                return scoped == null || f.getValue().containsAll(scoped);
                            })
                    // 只影响被排除取值的事件与问题无关。
                    && excluded.entrySet().stream()
                            .noneMatch(f -> {
                                List<String> scoped = e.scope().get(f.getKey());
                                return scoped != null && f.getValue().containsAll(scoped);
                            });
        }
    }

    ResolvedTime period(TimeRange range) {
        return time.resolve(new TimeSpec(null, null, range, List.of(), null, null));
    }

    /** 直接涉及该指标的同期事件，没有写明指标的事件视为影响全部指标。 */
    public List<BusinessEvent> direct(
            SemanticModel model,
            String metric,
            Scope scope,
            TimeRange range,
            Conditions conditions) {
        return visible(model, metric, scope, range, conditions)
                .filter(e -> e.metrics().isEmpty() || e.metrics().contains(metric))
                .toList();
    }

    /** 只涉及组成指标的同期事件。它们是线索，不能直接当作复合指标变化的原因。 */
    List<BusinessEvent> related(
            SemanticModel model,
            String metric,
            Collection<String> inputs,
            Scope scope,
            TimeRange range,
            Conditions conditions) {
        return visible(model, metric, scope, range, conditions)
                .filter(e ->
                        !e.metrics().contains(metric)
                                && e.metrics().stream().anyMatch(inputs::contains))
                .toList();
    }

    private java.util.stream.Stream<BusinessEvent> visible(
            SemanticModel model,
            String metric,
            Scope scope,
            TimeRange range,
            Conditions conditions) {
        ResolvedTime t = period(range);
        return model.events().stream()
                .filter(e -> e.overlaps(t.start(), t.end()))
                .filter(e -> permissions.allowsEvent(model, metric, scope, e.scope()))
                .filter(conditions::compatible);
    }
}

package io.staffos.agent;

import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.tool.EventMatcher;
import io.staffos.agent.tool.MetricParts;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.BusinessEvent;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/** 沿目录里的关系补全归因计划：同期事件涉及的维度，以及指标由哪几项算出。只使用当前权限下的语义模型，不访问图数据库。只会增加步骤，不会去掉原来的步骤，也不改用户自己选的维度。 */
public final class AttributionGraph {
    /** 自动拆解的维度总数上限。 */
    static final int MAX_DIMENSIONS = 4;

    /** 关闭、只统计差异、启用。 */
    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }

    /** 与原计划相比的差异，用于统计。 */
    public enum Outcome {
        UNCHANGED,
        DIMENSIONS,
        PARTS,
        BOTH,
        FAILED
    }

    /**
     * 对计划的补充。
     *
     * @param dimensions 需要追加的维度
     * @param inputs 复合指标的组成指标，用来查找相关事件
     * @param parts 是否检查指标构成
     */
    record Additions(List<String> dimensions, List<String> inputs, boolean parts) {
        static final Additions NONE = new Additions(List.of(), List.of(), false);

        Outcome outcome() {
            if (dimensions.isEmpty()) {
                return parts ? Outcome.PARTS : Outcome.UNCHANGED;
            }
            return parts ? Outcome.BOTH : Outcome.DIMENSIONS;
        }
    }

    private final Mode mode;
    private final EventMatcher events;
    private final QueryService queries;
    private final Consumer<Outcome> observer;

    public AttributionGraph(
            Mode mode, EventMatcher events, QueryService queries, Consumer<Outcome> observer) {
        this.mode = mode;
        this.events = events;
        this.queries = queries;
        this.observer = observer;
    }

    /** 影子模式只统计。任何异常都沿用原计划，不影响归因。 */
    Additions additions(
            Map<String, Object> vars,
            QuestionFrame frame,
            SemanticModel model,
            Scope scope,
            boolean chosen,
            Predicate<String> drillable) {
        if (mode == Mode.OFF) {
            return Additions.NONE;
        }
        Additions found;
        try {
            found = find(vars, frame, model, scope, chosen, drillable);
        } catch (RuntimeException e) {
            observer.accept(Outcome.FAILED);
            return Additions.NONE;
        }
        observer.accept(found.outcome());
        return mode == Mode.ACTIVE ? found : Additions.NONE;
    }

    private Additions find(
            Map<String, Object> vars,
            QuestionFrame frame,
            SemanticModel model,
            Scope scope,
            boolean chosen,
            Predicate<String> drillable) {
        String metric = String.valueOf(vars.get("metric"));
        TimeSpec time = frame.toQuery().time();
        TimeRange asked = time == null ? null : time.range();
        TimeRange range = asked == null ? TimeRange.relative("last_week", null) : asked;
        List<String> planned = new ArrayList<>();
        if (vars.get("dimensions") instanceof List<?> l) {
            l.forEach(d -> planned.add(String.valueOf(d)));
        }
        List<String> extra = new ArrayList<>();
        if (!chosen) {
            var conditions = new EventMatcher.Conditions(frame.filters(), frame.excluded());
            // 故障可以成为下降的主要原因，先核对它涉及的维度。
            List<BusinessEvent> ordered =
                    events.direct(model, metric, scope, range, conditions).stream()
                            .sorted(
                                    Comparator.comparing((BusinessEvent e) ->
                                                    !"incident".equals(e.type()))
                                            .thenComparing(
                                                    BusinessEvent::confidence,
                                                    Comparator.reverseOrder()))
                            .toList();
            for (BusinessEvent e : ordered) {
                // 按目录顺序取，事件范围的书写顺序不影响计划。
                for (Dimension dim : model.dimensions()) {
                    String key = dim.key();
                    if (planned.size() + extra.size() < MAX_DIMENSIONS
                            && e.scope().containsKey(key)
                            && !frame.filters().containsKey(key)
                            && !planned.contains(key)
                            && !extra.contains(key)
                            && drillable.test(key)) {
                        extra.add(key);
                    }
                }
            }
        }
        MetricParts parts = MetricParts.of(model, metric, scope).orElse(null);
        if (parts == null) {
            return new Additions(extra, List.of(), false);
        }
        try {
            queries.compile(
                    parts.query(range, String.valueOf(vars.get("compare")), frame.filterNode()),
                    parts.model(),
                    scope);
        } catch (BiException e) {
            // 查不了的构成不放进计划。
            return new Additions(extra, List.of(), false);
        }
        List<String> inputs =
                parts.caliber().isComposite()
                        ? parts.items().stream().map(MetricParts.Item::key).toList()
                        : List.of();
        return new Additions(extra, inputs, true);
    }

    /** 把补充内容写进计划变量。 */
    static void apply(Map<String, Object> vars, Additions a, SemanticModel model) {
        if (!a.dimensions().isEmpty()) {
            List<Object> dims = new ArrayList<>();
            if (vars.get("dimensions") instanceof List<?> l) {
                dims.addAll(l);
            }
            dims.addAll(a.dimensions());
            Map<Object, Object> names = new LinkedHashMap<>();
            if (vars.get("dimension_names") instanceof Map<?, ?> m) {
                names.putAll(m);
            }
            Map<String, String> notes = new LinkedHashMap<>();
            for (String key : a.dimensions()) {
                names.put(key, name(model, key));
                notes.put(key, "（同期事件涉及）");
            }
            vars.put("dimensions", dims);
            vars.put("dimension_names", names);
            vars.put("dimension_notes", notes);
        }
        if (a.parts()) {
            vars.put("composed", List.of(vars.get("metric")));
        }
        vars.put("related_metrics", a.inputs());
    }

    private static @Nullable String name(SemanticModel model, String key) {
        return model.dimension(key).map(Dimension::name).orElse(key);
    }
}

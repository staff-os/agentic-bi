package io.staffos.app.intelligence;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.config.GraphAssistSettings;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 问题缺少指标时，按已经说清的维度、取值和数据集在目录图上求交集，只推荐能一起查的指标。只使用当前权限下的进程内目录图，不访问图数据库，也不替用户选定指标。 */
@Component
public class GraphAssist {
    private static final int MAX_OPTIONS = 4;
    private static final int MAX_TRIALS = 8;
    private static final int MAX_LENGTH = 300;

    private final GraphAssistSettings.Mode mode;
    private final QueryService queries;
    private final RuleBasedQuestionParser rules;
    private final MeterRegistry meters;

    public GraphAssist(GraphAssistSettings settings, QueryService queries, MeterRegistry meters) {
        this.mode = settings.mode();
        this.queries = queries;
        this.rules = new RuleBasedQuestionParser(queries);
        this.meters = meters;
    }

    enum Status {
        /** 没有可用于筛选的条件，或图上没有依据。 */
        UNCHANGED,
        /** 选项都支持全部条件，并已通过试编译。 */
        NARROWED,
        /** 问题里还有没读懂的话，只从原候选中去掉不支持的指标。 */
        FILTERED,
        /** 没有指标支持全部条件，说明各自支持什么。 */
        PARTIAL
    }

    record Decision(Status status, ParseOutcome.Clarify reply) {}

    /** 影子模式返回原候选。任何异常都退回原候选，不影响问数。 */
    ParseOutcome.Clarify apply(
            ParseOutcome.Clarify baseline,
            String question,
            SemanticModel model,
            Scope scope,
            CatalogGraph graph) {
        if (mode == GraphAssistSettings.Mode.OFF) {
            return baseline;
        }
        try {
            var decision = resolve(baseline, question, model, scope, graph);
            meters.counter(
                            "bi.graph.assist.decisions",
                            "mode",
                            mode.name(),
                            "status",
                            decision.status().name(),
                            "changed",
                            Boolean.toString(
                                    !baseline.options().equals(decision.reply().options())))
                    .increment();
            return mode == GraphAssistSettings.Mode.ACTIVE ? decision.reply() : baseline;
        } catch (RuntimeException ex) {
            meters.counter("bi.graph.assist.failures", "mode", mode.name()).increment();
            return baseline;
        }
    }

    Decision resolve(
            ParseOutcome.Clarify baseline,
            String question,
            SemanticModel model,
            Scope scope,
            CatalogGraph graph) {
        var same = new Decision(Status.UNCHANGED, baseline);
        if (question.length() > MAX_LENGTH) {
            return same;
        }
        var needs = rules.needs(question, model, scope);
        if (needs == null) {
            return same;
        }
        Set<String> asked = constraints(question, needs, graph);
        // 目录里没有任何指标使用的维度不在图上，没有依据可说。
        if (asked.isEmpty() || !graph.nodes().keySet().containsAll(asked)) {
            return same;
        }
        Map<String, Set<String>> supported = graph.supports(asked);
        List<String> full =
                supported.entrySet().stream()
                        .filter(e -> e.getValue().size() == asked.size())
                        .map(Map.Entry::getKey)
                        .sorted(checkedFirst(model, scope, needs))
                        .toList();
        if (full.isEmpty()) {
            return partial(baseline, asked, supported, graph, needs.unread());
        }
        if (needs.unread()) {
            return filtered(baseline, graph, full, names(asked, graph));
        }
        List<String> usable =
                full.stream()
                        .limit(MAX_TRIALS)
                        .filter(key -> answers(question, key, model, scope))
                        .limit(MAX_OPTIONS)
                        .toList();
        String conditions = names(asked, graph);
        if (usable.isEmpty()) {
            return same;
        }
        String message =
                full.size() == 1
                        ? "没有识别到要看的指标。你可以查看的指标中，只有「"
                                + name(full.getFirst(), graph)
                                + "」支持"
                                + conditions
                                + "，要看它吗？"
                        : "没有识别到要看的指标。以下指标支持" + conditions + "，你想看哪个指标？";
        return new Decision(Status.NARROWED, ask(baseline, message, options(usable, graph)));
    }

    /** 没读懂的话可能在描述别的指标。图谱只从原候选里去掉不支持已知条件的，不新增也不按试编译删减，以免把条件相符的指标顶到前面，让人误以为它就是答案。 */
    private static Decision filtered(
            ParseOutcome.Clarify baseline,
            CatalogGraph graph,
            List<String> full,
            String conditions) {
        var names = full.stream().map(key -> name(key, graph)).distinct().toList();
        var kept = baseline.options().stream().filter(o -> names.contains(o.label())).toList();
        if (kept.equals(baseline.options())) {
            return new Decision(Status.UNCHANGED, baseline);
        }
        String message =
                kept.isEmpty()
                        ? "没有读懂你要看的内容。支持"
                                + conditions
                                + "的指标有「"
                                + String.join("」「", names.stream().limit(MAX_OPTIONS).toList())
                                + "」，如果要看它，请在问题里写出指标名称。"
                        : "没有识别到要看的指标。以下指标支持" + conditions + "，你想看哪个指标？";
        return new Decision(Status.FILTERED, ask(baseline, message, kept));
    }

    private static Set<String> constraints(
            String question, RuleBasedQuestionParser.Needs needs, CatalogGraph graph) {
        Set<String> out = new LinkedHashSet<>();
        needs.dimensions().forEach(d -> out.add("dimension:" + d));
        String text = question.toLowerCase(Locale.ROOT);
        graph.nodes().values().stream()
                .filter(n -> n.type().equals("dataset"))
                .filter(n ->
                        !n.name().isBlank() && text.contains(n.name().toLowerCase(Locale.ROOT)))
                .forEach(n -> out.add(n.id()));
        return out;
    }

    /** 管理员核对过的同条件问法优先，其余保持目录顺序。 */
    private static Comparator<String> checkedFirst(
            SemanticModel model, Scope scope, RuleBasedQuestionParser.Needs needs) {
        Set<String> verified = new LinkedHashSet<>();
        for (var q : model.verifiedQueries(scope.tenant())) {
            if (q.status() == VerifiedQueryStatus.ACTIVE
                    && q.dimensions().containsAll(needs.dimensions())) {
                verified.addAll(q.metrics());
            }
        }
        return Comparator.comparingInt(key -> verified.contains(key) ? 0 : 1);
    }

    private static Decision partial(
            ParseOutcome.Clarify baseline,
            Set<String> asked,
            Map<String, Set<String>> supported,
            CatalogGraph graph,
            boolean unread) {
        Map<Set<String>, List<String>> groups = new LinkedHashMap<>();
        supported.entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .sorted(Comparator.comparingInt(e -> -e.getValue().size()))
                .forEach(e ->
                        groups.computeIfAbsent(e.getValue(), k -> new ArrayList<>())
                                .add(e.getKey()));
        if (groups.isEmpty()) {
            return new Decision(Status.UNCHANGED, baseline);
        }
        // 轮流从各组取，避免支持同一条件的指标占满选项，看不到其他条件由谁支持。
        Map<Set<String>, List<String>> shown = new LinkedHashMap<>();
        int count = 0;
        for (int i = 0; i < MAX_OPTIONS; i++) {
            for (var group : groups.entrySet()) {
                if (count < MAX_OPTIONS && i < group.getValue().size()) {
                    shown.computeIfAbsent(group.getKey(), k -> new ArrayList<>())
                            .add(group.getValue().get(i));
                    count++;
                }
            }
        }
        List<String> best = shown.values().stream().flatMap(List::stream).toList();
        List<String> parts = new ArrayList<>();
        shown.forEach((has, keys) ->
                parts.add(
                        "「"
                                + String.join(
                                        "」「", keys.stream().map(key -> name(key, graph)).toList())
                                + "」支持"
                                + names(has, graph)));
        String message =
                "没有指标能同时支持"
                        + names(asked, graph)
                        + "。"
                        + String.join("，", parts)
                        + "。请先选一个指标，再调整条件。";
        var options = options(best, graph);
        if (unread) {
            options = baseline.options().stream().filter(options::contains).toList();
        }
        return new Decision(Status.PARTIAL, ask(baseline, message, options));
    }

    /** 用与点选相同的改写核对：读出来的只有这个指标，并且能在当前权限下编译。不取数。 */
    private boolean answers(String question, String metric, SemanticModel model, Scope scope) {
        String name = model.metric(metric).orElseThrow().name();
        var choice = new Turn.Choice("append", question.strip(), name, name);
        try {
            var parsed =
                    rules.parse(
                            Turn.rewrite(question, choice), model, scope, new Turn(null, choice));
            if (!(parsed instanceof ParseOutcome.Understood u)
                    || !u.frame().metrics().equals(List.of(metric))) {
                return false;
            }
            queries.compile(u.query(), model, scope);
            return true;
        } catch (BiException ex) {
            return false;
        }
    }

    private static ParseOutcome.Clarify ask(
            ParseOutcome.Clarify baseline,
            String message,
            List<ParseOutcome.Clarify.Option> options) {
        return new ParseOutcome.Clarify(message, baseline.kind(), baseline.text(), options);
    }

    private static List<ParseOutcome.Clarify.Option> options(
            List<String> keys, CatalogGraph graph) {
        return keys.stream()
                .map(key -> new ParseOutcome.Clarify.Option(name(key, graph), name(key, graph)))
                .distinct()
                .toList();
    }

    private static String name(String metric, CatalogGraph graph) {
        return graph.nodes().get("metric:" + metric).name();
    }

    private static String names(Set<String> ids, CatalogGraph graph) {
        return "「"
                + String.join("」「", ids.stream().map(id -> graph.nodes().get(id).name()).toList())
                + "」";
    }
}

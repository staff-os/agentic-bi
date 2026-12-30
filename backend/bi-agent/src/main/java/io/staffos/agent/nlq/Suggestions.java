package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Follow-ups worth offering under an answer: a drill along the dimension hierarchy, a split by a
 * dimension, a trend and a comparison. Each candidate is parsed as a follow-up of the answer and
 * kept only if it changes the answer and the engine can answer it for this user.
 */
public final class Suggestions {
    /** At most this many per answer. */
    public static final int MAX = 3;

    private final RuleBasedQuestionParser rules;

    public Suggestions(RuleBasedQuestionParser rules) {
        this.rules = rules;
    }

    /**
     * The suggestions for an answer.
     *
     * @param frame the answer's frame
     * @param answerable whether the engine can answer a frame for this user
     */
    public List<String> forAnswer(
            QuestionFrame frame,
            SemanticModel model,
            Scope scope,
            Predicate<QuestionFrame> answerable) {
        List<List<String>> groups = new ArrayList<>();
        if (frame.by() != null) {
            groups.add(List.of(QuestionFrame.AMOUNT.equals(frame.by()) ? "按变化率" : "按变化量"));
        }
        groups.add(drills(frame, model, scope));
        groups.add(splits(frame, model, scope));
        if (frame.grain() == null && frame.top() == null) {
            groups.add(List.of("看近8周趋势"));
        }
        if (frame.compare() == null
                && (frame.range() != null || frame.dates() != null)
                && frame.grain() == null) {
            groups.add(List.of("看环比"));
        }
        if (frame.calc() == null && frame.dimensions().size() == 1) {
            groups.add(List.of("看占比"));
        }
        List<String> out = new ArrayList<>();
        for (List<String> group : groups) {
            for (String text : group) {
                if (out.size() < MAX && works(text, frame, model, scope, answerable)) {
                    out.add(text);
                    break;
                }
            }
        }
        return out;
    }

    private boolean works(
            String text,
            QuestionFrame frame,
            SemanticModel model,
            Scope scope,
            Predicate<QuestionFrame> answerable) {
        try {
            ParseOutcome o = rules.parse(text, model, scope, new Turn(frame, null));
            if (!(o instanceof ParseOutcome.Understood u) || u.followUp() == null) {
                return false;
            }
            QuestionFrame next = u.frame();
            return !next.toMap().equals(frame.toMap()) && answerable.test(next);
        } catch (BiException ex) {
            // 答案的数据没有这个维度，而另外几份数据的维度同名时无法绑定。推荐问不通只能少推荐一条，不能影响答案。
            return false;
        }
    }

    /** A split dimension or a filtered value with a child level: 按省份拆开 / 华南各省份呢. */
    private static List<String> drills(QuestionFrame f, SemanticModel model, Scope scope) {
        List<String> out = new ArrayList<>();
        Set<String> sources = metricDatasets(f, model);
        for (String d : f.dimensions()) {
            children(d, model, scope, sources).forEach(c -> out.add("按" + c.name() + "拆开"));
        }
        for (Map.Entry<String, List<String>> e : f.filters().entrySet()) {
            if (e.getValue().size() == 1) {
                String value = e.getValue().get(0);
                children(e.getKey(), model, scope, sources)
                        .forEach(c -> out.add(value + "各" + c.name() + "呢"));
            }
        }
        return out;
    }

    /** Top-level dimensions the answer neither splits nor filters by. */
    private static List<String> splits(QuestionFrame f, SemanticModel model, Scope scope) {
        if (!f.dimensions().isEmpty()) {
            return List.of();
        }
        Set<String> sources = metricDatasets(f, model);
        return model.dimensions().stream()
                .filter(d -> d.parent() == null)
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .filter(d -> !f.filters().containsKey(d.key()))
                .filter(d -> presentOnAll(model, sources, d.key()))
                .map(d -> "按" + d.name() + "拆开")
                .toList();
    }

    private static List<Dimension> children(
            String key, SemanticModel model, Scope scope, Set<String> sources) {
        return model.dimensions().stream()
                .filter(d -> key.equals(d.parent()))
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .filter(d -> presentOnAll(model, sources, d.key()))
                .toList();
    }

    private static Set<String> metricDatasets(QuestionFrame f, SemanticModel model) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String metric : f.metrics()) {
            out.addAll(model.datasetsOf(metric));
        }
        return out;
    }

    private static boolean presentOnAll(
            SemanticModel model, Set<String> sources, String dimension) {
        if (sources.isEmpty()) {
            return true;
        }
        for (String key : sources) {
            if (model.dataset(key).flatMap(ds -> ds.fieldForDimension(dimension)).isEmpty()) {
                return false;
            }
        }
        return true;
    }
}

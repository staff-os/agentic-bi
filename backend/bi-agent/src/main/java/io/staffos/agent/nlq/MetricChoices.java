package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 只在当前用户可见的指标候选中处理名称冲突，保留已经确认的唯一原名。 */
final class MetricChoices {
    private MetricChoices() {}

    /** 对于多义词，只在本次识别的候选中按已确认的指标原名选择，不新增其他命中。 */
    static List<Hit> metrics(List<Hit> hits, SemanticModel model, Scope scope, Turn turn) {
        if (turn.choice() == null) {
            return hits;
        }
        Map<String, String> selected = new LinkedHashMap<>();
        for (var choice : turn.selections().toList()) {
            if (!choice.selectsMetric(model, scope)) {
                continue;
            }
            for (Hit hit : hits) {
                if (hit.kind() == Kind.METRIC
                        && hit.name().equals(choice.value())
                        && hit.matchedText().equalsIgnoreCase(choice.value())
                        && model.metric(hit.key())
                                .filter(m -> SemanticSearch.queryable(model, m, scope))
                                .isPresent()) {
                    selected.putIfAbsent(hit.matchedText().toLowerCase(Locale.ROOT), hit.key());
                }
            }
        }
        if (selected.isEmpty()) {
            return hits;
        }
        return hits.stream()
                .filter(h ->
                        h.kind() != Kind.METRIC
                                || h.key()
                                        .equals(
                                                selected.getOrDefault(
                                                        h.matchedText().toLowerCase(Locale.ROOT),
                                                        h.key())))
                .toList();
    }

    /** 用用户原文发起消歧，避免英文名称大小写不同时点选失效。 */
    static ParseOutcome.@Nullable Clarify severalMetrics(
            String question, List<Hit> hits, SemanticModel model, Scope scope) {
        Map<String, Set<String>> metricsByText = new LinkedHashMap<>();
        for (Hit h : hits) {
            if (h.kind() == SemanticSearch.Kind.METRIC) {
                metricsByText
                        .computeIfAbsent(
                                h.matchedText().toLowerCase(Locale.ROOT),
                                k -> new LinkedHashSet<>())
                        .add(h.key());
            }
        }
        for (Map.Entry<String, Set<String>> e : metricsByText.entrySet()) {
            if (e.getValue().size() > 1) {
                var match =
                        Pattern.compile(
                                        Pattern.quote(e.getKey()),
                                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                                .matcher(question);
                return clarifyMetric(
                        match.find() ? match.group() : e.getKey(), e.getValue(), model, scope);
            }
        }
        return null;
    }

    private static ParseOutcome.Clarify clarifyMetric(
            String text, Set<String> keys, SemanticModel model, Scope scope) {
        List<ParseOutcome.Clarify.Option> options = new ArrayList<>();
        for (String k : keys) {
            if (model.metric(k).filter(m -> SemanticSearch.queryable(model, m, scope)).isEmpty()) {
                continue;
            }
            String name = FrameText.metricName(model, k);
            if (options.stream().anyMatch(o -> o.value().equals(name))) {
                return new ParseOutcome.Clarify(
                        "存在同名指标，请先限定数据集或说明完整口径。", "revise", text, List.of());
            }
            options.add(new ParseOutcome.Clarify.Option(name, name));
        }
        if (options.isEmpty()) {
            return new ParseOutcome.Clarify("请先限定数据集并选择可查询的指标。", "revise", text, List.of());
        }
        return new ParseOutcome.Clarify("「" + text + "」可能指多个指标，你想看哪一个？", "replace", text, options);
    }
}

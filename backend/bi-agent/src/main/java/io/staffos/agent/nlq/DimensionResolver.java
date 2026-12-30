package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 将同名维度和取值绑定到本次指标依赖的数据集。没有新指标时才沿用上轮指标。 */
final class DimensionResolver {
    private DimensionResolver() {}

    record Result(List<Hit> hits, ParseOutcome.@Nullable Clarify clarification) {}

    private record Term(Kind kind, String text) {}

    static Result resolve(
            String question, List<Hit> hits, SemanticModel model, Scope scope, Turn turn) {
        List<String> metrics =
                hits.stream()
                        .filter(h -> h.kind() == Kind.METRIC)
                        .map(Hit::key)
                        .distinct()
                        .toList();
        QuestionFrame previous = turn.previous();
        if (metrics.isEmpty() && previous != null) {
            metrics = previous.metrics();
        }
        var sources =
                metrics.stream().flatMap(k -> model.datasetsOf(k).stream()).distinct().toList();
        Map<Term, Map<String, Hit>> groups = new LinkedHashMap<>();
        for (Hit hit : hits) {
            if (hit.kind() == Kind.METRIC) {
                continue;
            }
            groups.computeIfAbsent(term(hit), k -> new LinkedHashMap<>())
                    .putIfAbsent(hit.key(), hit);
        }
        Map<Term, String> selected = new LinkedHashMap<>();
        for (var entry : groups.entrySet()) {
            var choice =
                    turn.selections()
                            .filter(c -> "value".equals(c.kind()))
                            .filter(c -> entry.getKey().text().equalsIgnoreCase(c.text()))
                            .findFirst()
                            .orElse(null);
            // 业务取值可能已变化。即使现在只剩一个命中，也不能用它覆盖先前选定的维度。
            if (choice == null && entry.getValue().size() < 2) {
                continue;
            }
            var candidates =
                    entry.getValue().values().stream()
                            .filter(h ->
                                    sources.stream()
                                            .allMatch(k ->
                                                    model.dataset(k)
                                                            .flatMap(d ->
                                                                    d.fieldForDimension(h.key()))
                                                            .isPresent()))
                            .toList();
            if (choice != null) {
                if (candidates.stream().noneMatch(h -> h.key().equals(choice.value()))) {
                    return new Result(
                            List.of(),
                            new ParseOutcome.Clarify(
                                    "已选维度不再适用于当前指标，请重新确认数据范围。",
                                    "revise",
                                    choice.text(),
                                    List.of()));
                }
                selected.put(entry.getKey(), choice.value());
            } else if (candidates.isEmpty()) {
                if (sources.size() > 1) {
                    return new Result(
                            List.of(),
                            new ParseOutcome.Clarify(
                                    "「"
                                            + entry.getKey().text()
                                            + "」在不同数据集中的定义无法对齐。请指定同一份数据集的指标，或先确认共同维度。",
                                    "revise",
                                    question,
                                    List.of()));
                }
                throw new BiException(
                        ErrorCode.INVALID_QUERY,
                        "所选指标没有共同的「" + entry.getKey().text() + "」维度，请切换指标或数据集");
            } else if (candidates.size() == 1) {
                selected.put(entry.getKey(), candidates.getFirst().key());
            } else if (!metrics.isEmpty()) {
                return new Result(List.of(), clarify(candidates, model, scope));
            }
        }
        var filtered =
                hits.stream()
                        .filter(h -> h.key().equals(selected.getOrDefault(term(h), h.key())))
                        .toList();
        return new Result(filtered, null);
    }

    private static Term term(Hit h) {
        return new Term(h.kind(), h.matchedText().toLowerCase(Locale.ROOT));
    }

    private static ParseOutcome.Clarify clarify(List<Hit> hits, SemanticModel model, Scope scope) {
        String text = hits.getFirst().matchedText();
        var options =
                hits.stream()
                        .map(h -> {
                            String label = FrameText.dimName(model, h.key());
                            if (hits.stream().filter(other -> other.name().equals(h.name())).count()
                                    > 1) {
                                String source =
                                        model.datasets().stream()
                                                .filter(d ->
                                                        SemanticSearch.visible(
                                                                model, d.domain(), scope))
                                                .filter(d ->
                                                        d.fieldForDimension(h.key()).isPresent())
                                                .map(d -> d.name())
                                                .findFirst()
                                                .orElse("");
                                label += "（" + source + " · " + h.key() + "）";
                            }
                            return new ParseOutcome.Clarify.Option(label, h.key());
                        })
                        .toList();
        return new ParseOutcome.Clarify("「" + text + "」指的是哪个维度？", "value", text, options);
    }
}

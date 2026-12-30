package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 当前状态按记录计数，不按记录日期截断。明确指定状态、计数对象和单位才接受。 */
final class RecordStatus {
    private static final Pattern CURRENT =
            Pattern.compile("^" + RecordLanguage.WORDS.rxGroup("statusPrefix"));

    private RecordStatus() {}

    static boolean requested(String text) {
        return CURRENT.matcher(text).find();
    }

    static ParseOutcome.@Nullable Understood read(
            String text, SemanticModel model, Dataset ds, Scope scope, QueryService queries) {
        var tables =
                RecordTable.of(model, scope).stream()
                        .filter(t -> t.dataset().key().equals(ds.key()))
                        .toList();
        if (tables.size() != 1 || ds.family() != null) {
            return null;
        }
        var table = tables.getFirst();
        var count = model.metric(table.count()).orElseThrow();
        String noun = count.name().replaceFirst("数$", "");
        if (noun.length() < 2 || count.unit().isBlank()) {
            return null;
        }
        String qualifier =
                ds.name().length() >= 4
                        ? "(?:" + Pattern.quote(ds.name().substring(0, 2)) + ")?"
                        : "";
        var match =
                Pattern.compile(
                                CURRENT.pattern()
                                        + "(?:还)?(.{1,12}?)的"
                                        + qualifier
                                        + Pattern.quote(noun)
                                        + "(?:一共)?有多少"
                                        + Pattern.quote(count.unit())
                                        + "[?？]?$")
                        .matcher(text);
        if (!match.matches()) {
            return null;
        }
        var states =
                ds.fields().stream()
                        .filter(f -> f.dimension() != null && f.sensitivity() <= scope.clearance())
                        .map(f -> model.dimension(f.dimension()).orElseThrow())
                        .filter(d ->
                                RecordLanguage.state(d)
                                        && SemanticSearch.visible(model, d.domain(), scope))
                        .toList();
        if (states.size() != 1) {
            return null;
        }
        var state = states.getFirst();
        String word = match.group(1);
        var candidates = new java.util.LinkedHashSet<String>();
        candidates.add(word);
        for (var ending : RecordLanguage.WORDS.terms("status.negative")) {
            if (word.endsWith(ending)
                    && word.length() > ending.length() + 1
                    && RecordLanguage.WORDS.terms("status.root").stream()
                            .anyMatch(state.name()::contains)) {
                candidates.add(word.substring(0, word.length() - ending.length()));
            }
        }
        try {
            var result = queries.values(state.key(), ds, model, scope, List.copyOf(candidates));
            if (result.isEmpty() || !result.get().complete() || result.get().values().size() != 1) {
                return null;
            }
            word = result.get().values().getFirst();
            var frame =
                    new QuestionFrame(
                            List.of(count.key()),
                            List.of(),
                            Map.of(state.key(), List.of(word)),
                            Map.of(),
                            List.of(),
                            null,
                            "all_records",
                            null,
                            null,
                            null,
                            null,
                            null,
                            false,
                            null,
                            List.of(),
                            Extra.NONE);
            var query = frame.toQuery();
            queries.compile(query, model, scope);
            return new ParseOutcome.Understood(
                    query, frame.withUnderstood(FrameText.understood(frame, model)), "rule");
        } catch (BiException rejected) {
            return null;
        }
    }

    static boolean bind(
            String value,
            List<io.staffos.semantic.model.Dimension> dims,
            Dataset ds,
            SemanticModel model,
            Scope scope,
            QueryService queries,
            Map<String, List<String>> filters) {
        var states = dims.stream().filter(d -> RecordLanguage.state(d)).toList();
        if (states.size() != 1 || !filters.isEmpty()) {
            return false;
        }
        String key = states.getFirst().key();
        var result = queries.values(key, ds, model, scope, List.of(value));
        if (result.isEmpty()
                || !result.get().complete()
                || !result.get().values().equals(List.of(value))) {
            return false;
        }
        filters.put(key, List.of(value));
        return true;
    }

    /** 全国汇总只在地理目录有明确的顶层值域，且所有值都在行权限内时成立。 */
    static boolean nationwide(
            SemanticModel model, Scope scope, QueryService queries, Dataset ds, Metric metric) {
        var roots =
                model.dimensions().stream()
                        .filter(d ->
                                d.type() == DimensionType.GEO
                                        && d.parent() == null
                                        && ds.fieldForDimension(d.key()).isPresent()
                                        && SemanticSearch.visible(model, d.domain(), scope))
                        .toList();
        if (roots.size() != 1) {
            return false;
        }
        var geo = roots.getFirst();
        var values = geo.values().stream().map(v -> v.value()).distinct().toList();
        return values.size() > 1
                && RecordLanguage.WORDS.is("geo.national", geo.name())
                && queries.coversScope(model, metric.key(), scope, Map.of(geo.key(), values));
    }
}

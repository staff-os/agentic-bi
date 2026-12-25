package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Binds names in a query to semantic objects. Keys bind directly; names and synonyms bind when they
 * identify exactly one visible object. Several candidates is {@code AMBIGUOUS_FIELD} (the agent
 * turns the candidates into a choice), none is {@code UNKNOWN_FIELD} with suggestions.
 */
final class Binder {
    private final SemanticSearch search = new SemanticSearch();

    /** How to read a kind of semantic object. */
    private record Accessors<T>(
            Function<T, String> key,
            Function<T, String> name,
            Function<T, List<String>> synonyms,
            Function<T, String> domain,
            SemanticSearch.Kind kind,
            String what) {}

    private static final Accessors<Metric> METRIC =
            new Accessors<>(
                    Metric::key,
                    Metric::name,
                    Metric::synonyms,
                    Metric::domain,
                    SemanticSearch.Kind.METRIC,
                    "metric");
    private static final Accessors<Dimension> DIMENSION =
            new Accessors<>(
                    Dimension::key,
                    Dimension::name,
                    Dimension::synonyms,
                    Dimension::domain,
                    SemanticSearch.Kind.DIMENSION,
                    "dimension");

    Metric metric(SemanticModel model, String name, Scope scope) {
        Metric metric = bind(model, name, scope, model.metrics(), METRIC);
        if (Boolean.TRUE.equals(metric.offline())) {
            throw new BiException(ErrorCode.UNKNOWN_FIELD, "指标已下线，请选择其他指标");
        }
        return metric;
    }

    Dimension dimension(SemanticModel model, String name, Scope scope) {
        return bind(model, name, scope, model.dimensions(), DIMENSION);
    }

    /** Finds a dimension by key, name or synonym without failing; null when nothing matches. */
    @org.jspecify.annotations.Nullable Dimension dimensionOrNull(SemanticModel model, String name, Scope scope) {
        try {
            return dimension(model, name, scope);
        } catch (BiException e) {
            if (e.code() == ErrorCode.UNKNOWN_FIELD) {
                return null;
            }
            throw e;
        }
    }

    private <T> T bind(
            SemanticModel model,
            String name,
            Scope scope,
            java.util.Collection<T> all,
            Accessors<T> a) {
        Function<T, String> key = a.key();
        Function<T, String> display = a.name();
        Function<T, List<String>> synonyms = a.synonyms();
        Function<T, String> domain = a.domain();
        SemanticSearch.Kind kind = a.kind();
        String what = a.what();
        for (T t : all) {
            if (key.apply(t).equals(name)) {
                return t;
            }
        }
        String n = name.toLowerCase(Locale.ROOT);
        List<T> matches =
                all.stream()
                        .filter(t -> SemanticSearch.visible(model, domain.apply(t), scope))
                        .filter(t ->
                                display.apply(t).toLowerCase(Locale.ROOT).equals(n)
                                        || synonyms.apply(t).stream()
                                                .anyMatch(
                                                        s -> s.toLowerCase(Locale.ROOT).equals(n)))
                        .toList();
        if (matches.size() == 1) {
            return matches.get(0);
        }
        if (matches.size() > 1) {
            throw new BiException(
                    ErrorCode.AMBIGUOUS_FIELD,
                    "'" + name + "' matches several " + what + "s",
                    Map.of(
                            "field",
                            name,
                            "candidates",
                            matches.stream()
                                    .map(t -> Map.of("key", key.apply(t), "name", display.apply(t)))
                                    .toList()));
        }
        List<String> suggestions =
                search.search(model, name, scope).stream()
                        .filter(h -> h.kind() == kind)
                        .map(SemanticSearch.Hit::key)
                        .distinct()
                        .limit(5)
                        .toList();
        throw new BiException(
                ErrorCode.UNKNOWN_FIELD,
                "Unknown " + what + " '" + name + "'",
                Map.of("field", name, "suggestions", suggestions));
    }
}

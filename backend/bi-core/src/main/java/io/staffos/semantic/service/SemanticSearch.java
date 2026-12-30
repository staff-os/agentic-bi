package io.staffos.semantic.service;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Full-text recall over names, synonyms and value aliases, filtered by the domains the user may
 * see. Every hit says what matched and whether it was exact, so the agent can decide whether to ask
 * a clarifying question. A vector index can be added behind the same interface.
 */
public final class SemanticSearch {
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");

    /** What kind of object a hit is. */
    public enum Kind {
        METRIC,
        DIMENSION,
        DIMENSION_VALUE
    }

    /**
     * One search hit.
     *
     * @param kind object kind
     * @param key metric or dimension key
     * @param name display name
     * @param value the canonical dimension value for value hits
     * @param matchedOn name, synonym, key, value or alias
     * @param matchedText the text that matched
     * @param exact the whole query or term equals the matched text
     * @param score ranking score, higher is better
     */
    public record Hit(
            Kind kind,
            String key,
            String name,
            String value,
            String matchedOn,
            String matchedText,
            boolean exact,
            double score) {}

    /** Searches with {@code text} as one term (exact or contains). */
    public List<Hit> search(SemanticModel all, String text, Scope scope) {
        SemanticModel model = all.forTenant(scope.tenant());
        String q = text.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            return List.of();
        }
        List<Hit> hits = new ArrayList<>();
        for (Metric m : model.metrics()) {
            if (!queryable(model, m, scope)) {
                continue;
            }
            match(hits, Kind.METRIC, m.key(), m.name(), "", "key", m.key(), q);
            match(hits, Kind.METRIC, m.key(), m.name(), "", "name", m.name(), q);
            for (String s : m.synonyms()) {
                match(hits, Kind.METRIC, m.key(), m.name(), "", "synonym", s, q);
            }
        }
        for (Dimension d : model.dimensions()) {
            if (!visible(model, d.domain(), scope)) {
                continue;
            }
            match(hits, Kind.DIMENSION, d.key(), d.name(), "", "key", d.key(), q);
            match(hits, Kind.DIMENSION, d.key(), d.name(), "", "name", d.name(), q);
            for (String s : d.synonyms()) {
                match(hits, Kind.DIMENSION, d.key(), d.name(), "", "synonym", s, q);
            }
            for (var v : d.values()) {
                match(
                        hits,
                        Kind.DIMENSION_VALUE,
                        d.key(),
                        d.name(),
                        v.value(),
                        "value",
                        v.value(),
                        q);
                for (String a : v.aliases()) {
                    match(hits, Kind.DIMENSION_VALUE, d.key(), d.name(), v.value(), "alias", a, q);
                }
            }
        }
        return dedupe(hits);
    }

    /**
     * Finds every metric, dimension and value mentioned inside a sentence: the matched text must
     * appear in the sentence. Longer matches win over shorter ones that they contain.
     */
    public List<Hit> mentions(SemanticModel all, String sentence, Scope scope) {
        SemanticModel model = all.forTenant(scope.tenant());
        String s = sentence.toLowerCase(Locale.ROOT);
        List<Hit> hits = new ArrayList<>();
        for (Metric m : model.metrics()) {
            if (Boolean.TRUE.equals(m.offline()) || !visible(model, m.domain(), scope)) {
                continue;
            }
            contains(hits, Kind.METRIC, m.key(), m.name(), "", "name", m.name(), s);
            for (String syn : m.synonyms()) {
                contains(hits, Kind.METRIC, m.key(), m.name(), "", "synonym", syn, s);
            }
        }
        for (Dimension d : model.dimensions()) {
            if (!visible(model, d.domain(), scope)) {
                continue;
            }
            contains(hits, Kind.DIMENSION, d.key(), d.name(), "", "name", d.name(), s);
            for (String syn : d.synonyms()) {
                contains(hits, Kind.DIMENSION, d.key(), d.name(), "", "synonym", syn, s);
            }
            for (var v : d.values()) {
                // 状态码「10」会误中「10月」，有名称的数字代码只按名称识别。
                if (v.label() == null || !DIGITS.matcher(v.value()).matches()) {
                    contains(
                            hits,
                            Kind.DIMENSION_VALUE,
                            d.key(),
                            d.name(),
                            v.value(),
                            "value",
                            v.value(),
                            s);
                }
                for (String a : v.aliases()) {
                    contains(
                            hits,
                            Kind.DIMENSION_VALUE,
                            d.key(),
                            d.name(),
                            v.value(),
                            "alias",
                            a,
                            s);
                }
            }
        }
        // 按出现位置判断覆盖关系。同一句里，指标内的「城市」被覆盖，独立的「按城市」仍参与分组。
        int[] longestEnd = new int[s.length()];
        for (Hit hit : hits) {
            String word = hit.matchedText().toLowerCase(Locale.ROOT);
            for (int pos = s.indexOf(word); pos >= 0; pos = s.indexOf(word, pos + 1)) {
                longestEnd[pos] = Math.max(longestEnd[pos], pos + word.length());
            }
        }
        int previousEnd = 0;
        boolean[] keep = new boolean[s.length()];
        for (int pos = 0; pos < longestEnd.length; pos++) {
            keep[pos] = longestEnd[pos] > previousEnd;
            previousEnd = Math.max(previousEnd, longestEnd[pos]);
        }
        return dedupe(
                hits.stream()
                        .filter(hit -> {
                            String word = hit.matchedText().toLowerCase(Locale.ROOT);
                            for (int pos = s.indexOf(word);
                                    pos >= 0;
                                    pos = s.indexOf(word, pos + 1)) {
                                if (keep[pos] && longestEnd[pos] == pos + word.length()) {
                                    return true;
                                }
                            }
                            return false;
                        })
                        .toList());
    }

    /** 指标列表只展示能够计算的默认口径，复合指标的每个依赖也必须可用。 */
    public static boolean queryable(SemanticModel model, Metric metric, Scope scope) {
        SemanticModel own = model.forTenant(scope.tenant());
        return own.metric(metric.key()).isPresent()
                && queryable(own, metric, scope, new java.util.HashSet<>());
    }

    private static boolean queryable(
            SemanticModel model, Metric metric, Scope scope, Set<String> path) {
        String id = metric.defaultCaliber();
        if (Boolean.TRUE.equals(metric.offline())
                || id == null
                || !visible(model, metric.domain(), scope)
                || !path.add(metric.key())) {
            return false;
        }
        try {
            var caliber = model.caliber(id).orElse(null);
            if (caliber == null) {
                return false;
            }
            if (caliber.isComposite()) {
                return !metric.dependsOn().isEmpty()
                        && metric.dependsOn().stream()
                                .allMatch(key ->
                                        model.metric(key)
                                                .filter(child ->
                                                        queryable(model, child, scope, path))
                                                .isPresent());
            }
            var ds = model.dataset(caliber.dataset()).orElse(null);
            if (ds == null || !visible(model, ds.domain(), scope)) {
                return false;
            }
            for (var agg :
                    java.util.Arrays.asList(
                            caliber.aggregation(), caliber.numerator(), caliber.denominator())) {
                if (agg != null
                        && ds.field(agg.field())
                                .filter(field -> field.sensitivity() <= scope.clearance())
                                .isEmpty()) {
                    return false;
                }
            }
            return true;
        } finally {
            path.remove(metric.key());
        }
    }

    /** Domains visible to the scope: no role list means everyone; admins see all. */
    public static boolean visible(SemanticModel model, String domainKey, Scope scope) {
        Domain d = model.domain(domainKey).orElse(null);
        if (d == null) {
            return false;
        }
        if (scope.isAdmin() || d.visibleRoles().isEmpty()) {
            return true;
        }
        return d.visibleRoles().stream().anyMatch(scope::hasRole);
    }

    private static void match(
            List<Hit> hits,
            Kind kind,
            String key,
            String name,
            String value,
            String on,
            String text,
            String q) {
        String t = text.toLowerCase(Locale.ROOT);
        if (t.equals(q)) {
            hits.add(new Hit(kind, key, name, value, on, text, true, 10 + weight(on)));
        } else if (t.contains(q) || q.contains(t)) {
            hits.add(new Hit(kind, key, name, value, on, text, false, 5 + weight(on)));
        }
    }

    private static void contains(
            List<Hit> hits,
            Kind kind,
            String key,
            String name,
            String value,
            String on,
            String text,
            String sentence) {
        String t = text.toLowerCase(Locale.ROOT);
        if (t.length() >= 2 && sentence.contains(t)) {
            hits.add(new Hit(kind, key, name, value, on, text, true, t.length() + weight(on)));
        }
    }

    private static double weight(String on) {
        return switch (on) {
            case "key", "name", "value" -> 0.5;
            default -> 0.0;
        };
    }

    private static List<Hit> dedupe(List<Hit> hits) {
        Set<String> seen = new TreeSet<>();
        return hits.stream()
                .sorted(Comparator.comparingDouble(Hit::score).reversed())
                .filter(h -> seen.add(h.kind() + "|" + h.key() + "|" + h.value()))
                .toList();
    }
}

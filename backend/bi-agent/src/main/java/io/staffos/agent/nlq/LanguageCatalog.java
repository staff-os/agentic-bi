package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.datasource.jdbc.FallbackValueDetector;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 本地解析可复核已发布口径和直接源列。提供给模型的召回只使用公开语义名称、别名和键。 */
record LanguageCatalog(SemanticModel model, Scope scope, boolean local) {
    record Mention(int start, int end, String key) {}

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z][A-Za-z0-9_]{1,79}");
    private static final Vocabulary TERMS = Vocabulary.of("catalog");
    private static final Vocabulary GLOSS = Vocabulary.of("gloss");
    private static final Pattern PROTECTED = TERMS.pattern("operator");

    List<Mention> measures(String text) {
        var hits = new ArrayList<Mention>();
        for (var m : model.metrics()) {
            if (!SemanticSearch.queryable(model, m, scope)
                    || model.caliber(m.defaultCaliber())
                            .filter(c -> c.status() == CaliberStatus.ACTIVE)
                            .isEmpty()) {
                continue;
            }
            add(hits, text, m.key(), m.name(), local ? measureLabels(m) : m.synonyms());
        }
        return longest(hits);
    }

    private static final Pattern SAFE_LABEL = Pattern.compile("[\\p{L}][\\p{L}\\p{N} _-]{1,63}");
    private static final Pattern PRIVATE =
            Pattern.compile(
                    "(?iu)" + GLOSS.words("reserved.protected") + "|" + TERMS.words("private"));
    private static final Pattern AMBIGUOUS =
            Pattern.compile(
                    "(?iu)" + GLOSS.words("reserved.aggregate") + "|" + TERMS.words("ambiguous"));
    private static final Pattern WITH_UNIT = Pattern.compile("^(.+?)[（(]([^（）()]{1,16})[）)]$");

    /** 不从计算列、带内置过滤的指标、历史分段、快照或不同时间角色借用物理列名。 */
    private List<String> measureLabels(Metric metric) {
        var c = model.caliber(metric.defaultCaliber()).orElseThrow();
        var agg = c.aggregation();
        if (agg == null
                || agg.fn() != AggFunction.SUM
                || c.additivity() != Additivity.ADDITIVE
                || !c.filters().isEmpty()
                || metric.unit() == null
                || metric.unit().isBlank()) {
            return metric.synonyms();
        }
        var ds = model.dataset(c.dataset()).orElseThrow();
        var field = ds.field(agg.field()).orElse(null);
        if (field == null
                || field.semanticType() != SemanticType.MEASURE
                || !Objects.equals(c.timeField(), ds.timeField())) {
            return metric.synonyms();
        }
        return labels(ds, field, metric.synonyms(), metric);
    }

    private List<String> labels(
            Dataset ds,
            Dataset.DatasetField field,
            List<String> published,
            @Nullable Metric metric) {
        if (unsafe(ds, field)) {
            return published;
        }
        String column = field.expr().substring(ds.baseAlias().length() + 1);
        String description = Objects.toString(field.description(), "").strip();
        if (FallbackValueDetector.isProtectedColumnName(column)
                || FallbackValueDetector.isProtectedColumnName(field.key())
                || PRIVATE.matcher(description).find()
                || protectedSource(ds, column)) {
            return published;
        }
        var withUnit = WITH_UNIT.matcher(description);
        if (withUnit.matches()) {
            if (metric == null
                    || !withUnit.group(2).equals(SpokenMetrics.unit(metric))
                            && !withUnit.group(2).equals(metric.unit())) {
                return published;
            }
            description = withUnit.group(1).strip();
        }
        if (metric != null
                && (AMBIGUOUS.matcher(column.replace('_', ' ')).find()
                        || AMBIGUOUS.matcher(description).find())) {
            return published;
        }
        var names = new ArrayList<>(published);
        if (SAFE_LABEL.matcher(description).matches()) {
            names.add(description);
        }
        if (scope.isAdmin() || scope.hasRole(Scope.DATA_STEWARD) || scope.hasRole("sql_explorer")) {
            names.add(column);
            names.add(column.replace('_', ' '));
        }
        return List.copyOf(names);
    }

    private boolean unsafe(Dataset ds, Dataset.DatasetField field) {
        return ds.customSql()
                || ds.family() != null
                || field.calculated()
                || !field.inputs().isEmpty()
                || field.sensitivity() >= 2
                || field.sensitivity() > scope.clearance()
                || !field.expr().startsWith(ds.baseAlias() + ".");
    }

    private boolean protectedSource(Dataset ds, String column) {
        var base = model.table(ds.dataSource(), ds.baseTable()).orElse(null);
        if (base == null) {
            return false;
        }
        var columns =
                base.columns().stream().filter(c -> c.name().equalsIgnoreCase(column)).toList();
        return columns.size() != 1
                || columns.getFirst().sensitivity() >= 2
                || columns.getFirst().sensitivity() > scope.clearance();
    }

    private static void add(
            List<Mention> matches, String text, String key, String name, List<String> aliases) {
        Set<String> labels = new LinkedHashSet<>(aliases);
        labels.add(name);
        if (IDENTIFIER.matcher(key).matches()) {
            labels.add(key);
            labels.add(key.replace('_', ' '));
        }
        nounForms(labels);
        for (var term : labels) {
            if (term.isBlank() || term.length() > text.length()) {
                continue;
            }
            String word = NormalizedText.of(term).text().strip();
            if (word.isEmpty()
                    || word.length() < 2
                            && Character.UnicodeScript.of(word.charAt(0))
                                    == Character.UnicodeScript.LATIN
                    || PROTECTED.matcher(word).find()) {
                continue;
            }
            for (int pos = 0; pos <= text.length() - word.length(); pos++) {
                int end = pos + word.length();
                if (text.regionMatches(true, pos, word, 0, word.length())
                        && !Vocabulary.inside(text, pos)
                        && !Vocabulary.inside(text, end)) {
                    matches.add(new Mention(pos, end, key));
                }
            }
        }
    }

    /** 只去掉完全被长术语包含的短命中，交叉片段和同名键同时保留供消歧。 */
    private static List<Mention> longest(List<Mention> hits) {
        var result = new ArrayList<Mention>();
        int farthest = -1;
        int start = -1;
        for (var m :
                hits.stream()
                        .distinct()
                        .sorted(
                                Comparator.comparingInt(Mention::start)
                                        .thenComparing(
                                                Comparator.comparingInt(Mention::end).reversed())
                                        .thenComparing(Mention::key))
                        .toList()) {
            if (m.end() > farthest || m.end() == farthest && m.start() == start) {
                result.add(m);
                farthest = m.end();
                start = m.start();
            }
        }
        return result;
    }

    @Nullable Dataset common(List<String> measures) {
        Set<String> datasets = new LinkedHashSet<>();
        for (String key : measures) {
            var m = model.metric(key).orElse(null);
            if (m == null || !SemanticSearch.queryable(model, m, scope)) {
                return null;
            }
            datasets.addAll(model.datasetsOf(key));
        }
        return datasets.size() == 1 ? model.dataset(datasets.iterator().next()).orElse(null) : null;
    }

    boolean partOfGroup(String text, int start, int end) {
        var prefix =
                Vocabulary.of("query")
                        .pattern("group.by")
                        .matcher(text)
                        .region(start, text.length());
        if (!prefix.lookingAt() || prefix.end() >= end) {
            return false;
        }
        int offset = prefix.end();
        while (offset < end && text.charAt(offset) == ' ') {
            offset++;
        }
        int at = offset;
        return measures(text).stream()
                .map(Mention::key)
                .distinct()
                .map(k -> common(List.of(k)))
                .filter(Objects::nonNull)
                .distinct()
                .flatMap(ds -> groups(text, dimensions(ds)).stream())
                .anyMatch(d -> d.start() == at && d.end() > end);
    }

    List<Dimension> dimensions(Dataset dataset) {
        return dataset.fields().stream()
                .filter(f -> f.sensitivity() <= scope.clearance())
                .map(Dataset.DatasetField::dimension)
                .filter(Objects::nonNull)
                .distinct()
                .map(model::dimension)
                .flatMap(java.util.Optional::stream)
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .map(d -> local ? withLabels(dataset, d) : d)
                .toList();
    }

    private Dimension withLabels(Dataset ds, Dimension d) {
        var fields = ds.fields().stream().filter(f -> d.key().equals(f.dimension())).toList();
        if (fields.size() != 1 || fields.getFirst().semanticType() != SemanticType.DIMENSION) {
            return d;
        }
        var labels = labels(ds, fields.getFirst(), d.synonyms(), null);
        return new Dimension(
                d.key(), d.name(), labels, d.domain(), d.type(), d.parent(), d.values());
    }

    List<Mention> groups(String text, List<Dimension> dimensions) {
        List<Mention> hits = new ArrayList<>();
        for (var d : dimensions) {
            add(hits, text, d.key(), d.name(), d.synonyms());
        }
        return longest(hits);
    }

    /** 只扩展词典明确认可的词形，保留原短语的全部限定词。 */
    private static void nounForms(Set<String> labels) {
        for (String label : List.copyOf(labels)) {
            if (label.length() > 64 || !PHRASE.matcher(label).matches()) {
                continue;
            }
            int from = Math.max(label.lastIndexOf(' '), label.lastIndexOf('-')) + 1;
            String form = TERMS.meaning("form", label.substring(from));
            if (!form.isEmpty()) {
                String prefix = label.substring(0, from);
                TERMS.terms("form." + form).forEach(word -> labels.add(prefix + word));
            }
        }
    }

    private static final Pattern PHRASE =
            Pattern.compile("[\\p{L}\\p{M}]+(?:[ -][\\p{L}\\p{M}]+){0,5}");
}

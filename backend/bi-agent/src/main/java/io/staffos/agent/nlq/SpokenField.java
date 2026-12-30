package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.QuantityUnit;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 只使用授权原列及与它绑定的口径核对名称和单位，不将平均值等聚合名当作单条记录。 */
public record SpokenField(DatasetField field, Set<String> names, String unit) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final Pattern LABEL =
            Pattern.compile(
                    "^(.{1,64}?)(?:\\s*[（(【\\[]\\s*(?:单位\\s*[:：]?\\s*)?([^\\s()（）\\[\\]【】]{1,10})\\s*[）)】\\]]|(?:\\s+|_)([\\p{IsHan}A-Za-z³㎡]{1,8}))$");
    private static final Pattern KNOWN =
            Pattern.compile(LEXICON.expand("(?:[百千万亿]?元|{{field.unit}}|%|％)"));

    public static @Nullable SpokenField resolve(
            String term,
            String wanted,
            Dataset ds,
            SemanticModel model,
            Scope scope,
            List<Metric> metrics) {
        String text = term.strip();
        if (text.length() < 2 || text.matches(LEXICON.expand("^(?:{{field.aggregate}}).*"))) {
            return null;
        }
        var evidence = units(model, metrics, ds.key(), scope);
        var candidates =
                ds.fields().stream()
                        .filter(f ->
                                f.semanticType() == SemanticType.MEASURE
                                        && f.sensitivity() <= scope.clearance()
                                        && !f.calculated())
                        .map(f -> describe(f, evidence.getOrDefault(f.key(), Set.of())))
                        .filter(item -> item.names().contains(text))
                        .toList();
        if (candidates.size() != 1) {
            return null;
        }
        var answer = candidates.getFirst();
        if (answer.unit().equals("?")
                || !wanted.isBlank() && !canonical(wanted).equals(answer.unit())) {
            return null;
        }
        return answer;
    }

    private static String canonical(String raw) {
        var quantity = QuantityUnit.parse(raw);
        if (quantity != null) {
            return quantity.label();
        }
        return switch (raw) {
            case "人民币", "人民币元", "CNY", "RMB" -> "元";
            case "USD" -> "美元";
            case "EUR" -> "欧元";
            default -> raw;
        };
    }

    private static Map<String, Set<String>> units(
            SemanticModel model, List<Metric> metrics, String dataset, Scope scope) {
        Map<String, Set<String>> evidence = new java.util.LinkedHashMap<>();
        for (var metric : metrics) {
            if (metric.defaultCaliber() == null
                    || !io.staffos.semantic.service.SemanticSearch.queryable(
                            model, metric, scope)) {
                continue;
            }
            var c = model.caliber(metric.defaultCaliber()).orElseThrow();
            var agg = c.aggregation();
            if (dataset.equals(c.dataset())
                    && agg != null
                    && agg.fn() != AggFunction.COUNT
                    && agg.fn() != AggFunction.COUNT_DISTINCT
                    && !metric.unit().isBlank()) {
                evidence.computeIfAbsent(agg.field(), k -> new LinkedHashSet<>())
                        .add(canonical(metric.unit()));
            }
        }
        return evidence;
    }

    private static SpokenField describe(DatasetField field, Set<String> evidence) {
        var units = new LinkedHashSet<>(evidence);
        var names = new LinkedHashSet<String>();
        String description = Objects.toString(field.description(), "").strip();
        int split = description.indexOf('：');
        if (split > 0 && !description.substring(0, split).matches(".*[（(【\\[].*")) {
            String primary = description.substring(0, split).strip();
            String dictionary = description.substring(split + 1).strip();
            label(primary, units, names);
            if (primary.matches("[a-zA-Z][a-zA-Z_0-9]{0,23}")
                    && LABEL.matcher(dictionary).matches()) {
                label(dictionary, units, names);
            }
        } else {
            label(description, units, names);
        }
        return new SpokenField(
                field,
                Set.copyOf(names),
                units.size() > 1 ? "?" : units.isEmpty() ? "" : units.getFirst());
    }

    private static void label(String label, Set<String> units, Set<String> names) {
        names.add(label);
        var match = LABEL.matcher(label);
        if (!match.matches()) {
            return;
        }
        String unit = canonical(match.group(2) != null ? match.group(2) : match.group(3));
        if (!units.contains(unit)
                && QuantityUnit.parse(unit) == null
                && !KNOWN.matcher(unit).matches()) {
            return;
        }
        units.add(unit);
        names.add(match.group(1).strip());
    }
}

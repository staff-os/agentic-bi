package io.staffos.modeling;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 仅清理本轮自动生成的别名。主名称和当前可见的既有绑定优先，候选顺序不参与决策。 */
final class MetricAliases {
    private static final Vocabulary TERMS = Vocabulary.of("measures");

    private final Set<String> occupied = new HashSet<>();
    private final Map<String, Integer> uses = new HashMap<>();

    private MetricAliases() {}

    static List<MetricSpec> stable(
            List<MetricSpec> candidates,
            DatasetSpec draft,
            SemanticModel model,
            Scope scope,
            List<String> warnings) {
        var index = new MetricAliases();
        model.metrics().stream()
                .filter(m -> SemanticSearch.queryable(model, m, scope))
                .forEach(m -> index.reserve(m.name(), m.synonyms()));
        model.dimensions().stream()
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .forEach(d -> index.reserve(d.name(), d.synonyms()));
        draft.metrics().forEach(m -> index.reserve(m.name(), m.synonyms()));
        draft.dimensions().forEach(d -> index.reserve(d.name(), d.synonyms()));
        var free =
                candidates.stream()
                        .filter(m -> !index.occupied.contains(normalized(m.name())))
                        .toList();
        if (free.size() != candidates.size()) {
            warnings.add("已阻止：部分新指标名称与已有名称或别名相同，请先明确业务对象。");
        }
        for (var metric : free) {
            index.occupied.add(normalized(metric.name()));
            metric.synonyms().stream()
                    .map(MetricAliases::normalized)
                    .distinct()
                    .forEach(s -> index.uses.merge(s, 1, Integer::sum));
        }
        var clean = free.stream().map(metric -> index.clean(metric, draft.name())).toList();
        if (!clean.equals(free)) {
            warnings.add("已省略与其他口径重名或会改变计算范围的自动别名。");
        }
        return clean;
    }

    private void reserve(String label, List<String> synonyms) {
        occupied.add(normalized(label));
        synonyms.stream().map(MetricAliases::normalized).forEach(occupied::add);
    }

    private MetricSpec clean(MetricSpec metric, String source) {
        var words =
                metric.synonyms().stream()
                        .filter(word -> {
                            var key = normalized(word);
                            // 跨来源同名时，限定后的显示名称带数据集前缀。原始名称仍须作为候选参与歧义判断。
                            if (!key.isBlank() && metric.name().equals(source + "·" + word)) {
                                return true;
                            }
                            return !key.isBlank()
                                    && !occupied.contains(key)
                                    && uses.getOrDefault(key, 0) == 1
                                    && TERMS.terms("alias.total").stream()
                                            .noneMatch(key::startsWith)
                                    && !key.matches(
                                            TERMS.rx("alias.generic") + TERMS.rx("alias.counter"));
                        })
                        .distinct()
                        .toList();
        if (words.equals(metric.synonyms())) {
            return metric;
        }
        return new MetricSpec(
                metric.key(),
                metric.name(),
                words,
                metric.description(),
                metric.aggregation(),
                metric.numerator(),
                metric.denominator(),
                metric.filters(),
                metric.additivity(),
                metric.unit(),
                metric.format(),
                metric.polarity(),
                metric.fileEvidence());
    }

    static String normalized(String label) {
        return Normalizer.normalize(label, Normalizer.Form.NFKC)
                .replaceAll("[\\s\\p{Z}]+", "")
                .toLowerCase(Locale.ROOT);
    }
}

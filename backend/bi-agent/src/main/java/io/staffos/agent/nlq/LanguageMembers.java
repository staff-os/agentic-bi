package io.staffos.agent.nlq;

import io.staffos.datasource.jdbc.FallbackValueDetector;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 一组取值只能共同指向一个维度。目录别名不能抢先遮住另一列或同列的真实原值。 */
record LanguageMembers(
        LanguageCatalog catalog,
        Dataset dataset,
        QueryService queries,
        boolean active,
        LanguageInput input) {
    record Bound(String key, List<String> values) {}

    private static final int MAX_CANDIDATES = 8;

    @Nullable Bound resolve(@Nullable String key, List<String> tokens) {
        var terms = tokens.stream().map(input::decode).toList();
        var dimensions = catalog.dimensions(dataset);
        boolean inferred = key == null || key.isBlank();
        if (terms.isEmpty()
                || inferred
                        && (dimensions.size() > MAX_CANDIDATES
                                || terms.stream().anyMatch(term -> term.length() > 32))) {
            return null;
        }
        Bound found = null;
        for (var dimension : dimensions) {
            if (!inferred && !dimension.key().equals(key)) {
                continue;
            }
            if (inferred && !safeToProbe(dimension)) {
                return null;
            }
            var values = match(dimension, terms);
            if (values == null) {
                return null;
            }
            if (!values.isEmpty()) {
                if (found != null) {
                    return null;
                }
                found = new Bound(dimension.key(), values);
            }
        }
        return found;
    }

    private boolean safeToProbe(Dimension dimension) {
        var field = dataset.fieldForDimension(dimension.key()).orElse(null);
        return field != null
                && field.sensitivity() < 2
                && !FallbackValueDetector.isProtectedColumnName(field.key());
    }

    /** 空集合表示已排除该列，无法查全或别名有歧义则返回 null，停止整次绑定。 */
    private @Nullable List<String> match(Dimension dimension, List<String> terms) {
        var expected = new ArrayList<String>();
        boolean declared = true;
        for (var term : terms) {
            var aliases =
                    dimension.values().stream()
                            .filter(v ->
                                    v.value().equalsIgnoreCase(term)
                                            || v.text().equalsIgnoreCase(term)
                                            || v.aliases().stream()
                                                    .anyMatch(term::equalsIgnoreCase))
                            .map(Dimension.DimensionValue::value)
                            .distinct()
                            .limit(2)
                            .toList();
            declared &= !aliases.isEmpty();
            String value = aliases.isEmpty() ? term : aliases.getFirst();
            if (aliases.size() > 1 || expected.contains(value)) {
                return null;
            }
            expected.add(value);
        }
        if (!active) {
            return declared ? List.copyOf(expected) : List.of();
        }
        // 原词和标准值合并做一次授权查验，既不展开整个字典，也不按返回顺序猜对应关系。
        var wanted = new LinkedHashSet<>(expected);
        wanted.addAll(terms);
        var result =
                queries.values(
                        dimension.key(),
                        dataset,
                        catalog.model(),
                        catalog.scope(),
                        List.copyOf(wanted));
        if (result.isEmpty() || !result.get().complete()) {
            return null;
        }
        var actual = result.get().values();
        if (!actual.containsAll(expected)) {
            return declared ? null : List.of();
        }
        return actual.size() == expected.size() ? List.copyOf(expected) : null;
    }
}

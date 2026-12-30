package io.staffos.agent.nlq;

import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 普通问数仅复用已发布的共同维度，不在问句中临时连表、借用同名维度或跳过分支筛选。 */
final class LanguageFacts {
    private LanguageFacts() {}

    static @Nullable QuestionFrame read(
            LanguageCatalog catalog, LanguageWindow window, List<String> labels) {
        var range = window.range();
        if (range == null || window.comparison() != null || labels.size() != 2) {
            return null;
        }
        var left = catalog.model().metric(labels.getFirst()).orElseThrow();
        var right = catalog.model().metric(labels.getLast()).orElseThrow();
        String unit = left.unit();
        if (unit == null || unit.isBlank() || !unit.equals(right.unit())) {
            return null;
        }
        var a = source(catalog, left);
        var b = source(catalog, right);
        if (a == null
                || b == null
                || a.key().equals(b.key())
                || !a.dataSource().equals(b.dataSource())
                || !a.domain().equals(b.domain())) {
            return null;
        }
        return bind(catalog, window, range, labels, a, b);
    }

    private static @Nullable Dataset source(LanguageCatalog catalog, Metric m) {
        Dataset ds = catalog.common(List.of(m.key()));
        if (ds == null
                || ds.customSql()
                || ds.family() != null
                || Objects.toString(ds.timeField(), "").isBlank()) {
            return null;
        }
        var c = catalog.model().caliber(m.defaultCaliber()).orElseThrow();
        var a = c.aggregation();
        return a != null
                        && a.fn() == AggFunction.SUM
                        && c.additivity() == Additivity.ADDITIVE
                        && c.dataset().equals(ds.key())
                        && Objects.equals(c.timeField(), ds.timeField())
                        && c.filters().isEmpty()
                        && !"percent".equals(m.format())
                ? ds
                : null;
    }

    private static @Nullable QuestionFrame bind(
            LanguageCatalog catalog,
            LanguageWindow window,
            TimeRange range,
            List<String> labels,
            Dataset left,
            Dataset right) {
        // 在两份目录上分别解释同一句话，键相同且两边都唯一命中时才能合并。
        var a = LanguageRequest.read(window.remaining(), catalog, labels, catalog.dimensions(left));
        if (a == null
                || a.ratio()
                || a.groups().size() != 1
                || !a.predicates().isEmpty()
                || a.rank() != null
                || a.clearRank()
                || !a.equals(
                        LanguageRequest.read(
                                window.remaining(), catalog, labels, catalog.dimensions(right)))) {
            return null;
        }
        String key = a.groups().getFirst();
        var l = left.fieldForDimension(key).orElseThrow();
        var r = right.fieldForDimension(key).orElseThrow();
        if (!Objects.equals(l.dataType(), r.dataType())
                || l.sensitivity() >= 2
                || r.sensitivity() >= 2
                || left.fields().stream().filter(f -> key.equals(f.dimension())).count() != 1
                || right.fields().stream().filter(f -> key.equals(f.dimension())).count() != 1) {
            return null;
        }
        return MultilingualQueries.assemble(a, window, null, range, labels, null, null);
    }
}

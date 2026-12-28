package io.staffos.agent.nlq;

import io.staffos.semantic.model.Metric;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 明确的记录门槛只能在同源过滤后汇总，与分组后的数值门槛分开。 */
record SpokenRecordSlice(SpokenValues values, SpokenColumns columns) {
    private static final Pattern CONDITIONS =
            Pattern.compile(
                    "^(?:仅看|只看|统计)?([^，,、]{1,22})[，,、]([^，,、]{3,36})的([^，,、]{1,22})[，,](?:一共|总共|共|合计|总计)?(.+)$");

    @Nullable QuestionFrame read(String text, Dates dates) {
        var match = CONDITIONS.matcher(text);
        if (!match.matches()) {
            return null;
        }
        var checks =
                new SpokenRowLimits(values.ds(), values.scope(), values.model(), columns.metrics());
        var records = columns.metrics().stream().filter(checks::recordKey).toList();
        if (records.size() != 1) {
            return null;
        }
        var row = checks.limit(match.group(2), records.getFirst().name().replaceFirst("数$", ""));
        if (row == null) {
            return null;
        }
        var target = amount(match.group(4));
        if (target == null) {
            return null;
        }
        var terms = new LinkedHashMap<String, List<String>>();
        for (int i : List.of(1, 3)) {
            String term = match.group(i);
            var dim = values.uniqueDimension(List.of(term));
            if (dim == null || terms.containsKey(dim.key())) {
                return null;
            }
            terms.put(dim.key(), List.of(dim.normalize(term)));
        }
        return new QuestionFrame(
                List.of(target.key()),
                List.of(),
                terms,
                Map.of(),
                List.of(),
                dates,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                List.of(),
                Extra.NONE.withRows(List.of(row)));
    }

    private @Nullable Metric amount(String text) {
        var matches =
                columns.metrics().stream()
                        .filter(columns::additive)
                        .filter(m -> matches(text, m))
                        .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private static boolean matches(String text, Metric m) {
        String unit = SpokenMetrics.unit(m);
        if (unit.isBlank()) {
            return false;
        }
        var names = new java.util.ArrayList<>(m.synonyms());
        names.add(m.name());
        for (var name : names) {
            String stem = SpokenMetrics.action(name, unit);
            if ((stem.length() >= 2 || m.synonyms().contains(stem))
                    && text.matches(Pattern.quote(stem) + "了?(?:几|多少)" + Pattern.quote(unit))) {
                return true;
            }
            if (text.matches("(?:几|多少)" + Pattern.quote(unit) + Pattern.quote(name))
                    || text.equals(name)) {
                return true;
            }
        }
        return false;
    }
}

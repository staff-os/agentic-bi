package io.staffos.agent.nlq;

import static io.staffos.agent.nlq.RecordLanguage.WORDS;
import static io.staffos.agent.nlq.RecordLanguage.literal;

import io.staffos.query.protocol.QuantityUnit;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 记录数量、带单位的总量和记录属性分别按同一份授权模型解析。不依赖某个业务指标的固定名称。 */
record SpokenRecords(
        SpokenCalculations source, Metric count, List<String> nouns, List<String> actions) {
    private static final String HOW = WORDS.rx("counter.action");
    private static final Pattern TOTAL =
            Pattern.compile("(.+)[，,]" + WORDS.rx("sentence.amount") + "?" + HOW + "(.{1,8})$");
    private static final Pattern LONGEST =
            Pattern.compile("^" + WORDS.rx("duration.extreme") + "的?一");

    static SpokenRecords of(SpokenCalculations source, Metric count) {
        var nouns = RecordLanguage.nouns(count);
        var labels = new ArrayList<>(nouns);
        labels.add(source.ds().name());
        return new SpokenRecords(
                source, count, nouns, RecordLanguage.activities(labels.toArray(String[]::new)));
    }

    record Read(
            List<Metric> metrics,
            String remaining,
            boolean longest,
            Extra.@Nullable RowLimit missing,
            Map<String, List<String>> filters) {}

    static boolean paired(String text) {
        return TOTAL.matcher(text).matches();
    }

    private @Nullable Metric total(String unit) {
        var totals =
                source.metrics().stream()
                        .filter(m ->
                                !m.equals(count)
                                        && source.summable(m)
                                        && source.plainSum(m)
                                        && SpokenMetrics.unit(m).equals(unit)
                                        && sameTime(m))
                        .toList();
        return totals.size() == 1 ? totals.getFirst() : null;
    }

    private boolean sameTime(Metric metric) {
        var model = source.model();
        return Objects.equals(
                model.caliber(metric.defaultCaliber()).orElseThrow().timeField(),
                model.caliber(count.defaultCaliber()).orElseThrow().timeField());
    }

    private @Nullable String stripAction(String text) {
        if (actions.isEmpty()) {
            return null;
        }
        var pattern = Pattern.compile("(?:各|分别)?" + literal(actions) + "(?:了|的|进来的)?$");
        var end = pattern.matcher(text);
        return end.find() ? end.replaceFirst("") : null;
    }

    private @Nullable String countPhrase(String text, boolean grouped) {
        String object = literal(nouns);
        String unit = Pattern.quote(count.unit());
        String head = "(?:有?" + HOW + unit + object + "|" + object + "有?" + HOW + unit + ")";
        var normal = Pattern.compile(head + "$").matcher(text);
        if (normal.find()) {
            String before = normal.replaceFirst("");
            String left = stripAction(before);
            return left != null ? left : before;
        }
        var byUnit = Pattern.compile(HOW + unit + "$").matcher(text);
        if (byUnit.find()) {
            String before = byUnit.replaceFirst("");
            var prefix = stripAction(before);
            if (prefix != null) {
                return prefix;
            }
            if (before.endsWith("有")
                    && RecordLanguage.noun(count)
                            .equals(before.substring(0, before.length() - 1) + count.unit())) {
                return "";
            }
            var state = Pattern.compile("(" + WORDS.rx("state.action") + ")了$").matcher(before);
            if (state.find()) {
                return state.replaceFirst("已$1");
            }
        }
        if (grouped) {
            var group = Pattern.compile(object + "[，,]?各?有多少$").matcher(text);
            if (group.find()) {
                return group.replaceFirst("");
            }
        }
        return null;
    }

    @Nullable Read parse(String text, boolean grouped) {
        if (count.unit().isBlank() || nouns.isEmpty()) {
            return null;
        }
        var pair = TOTAL.matcher(text);
        if (pair.matches()) {
            String left = countPhrase(pair.group(1), grouped);
            Metric measure = total(pair.group(2));
            if (left != null && measure != null) {
                return new Read(List.of(count, measure), left, false, null, Map.of());
            }
            return null;
        }
        if (LONGEST.matcher(text).find()) {
            return longest(text);
        }
        var missing = missing(text);
        if (missing != null) {
            return missing;
        }
        String left = countPhrase(text, grouped);
        if (left == null) {
            return null;
        }
        var filters = new LinkedHashMap<String, List<String>>();
        String cleaned = booleanValue(left, filters);
        if (cleaned == null) {
            return null;
        }
        return new Read(
                List.of(count), cleaned.replaceFirst("^因为(?=.+)", ""), false, null, filters);
    }

    private @Nullable Read longest(String text) {
        String body = LONGEST.matcher(text).replaceFirst("");
        String unit = Pattern.quote(count.unit());
        var prefix =
                Pattern.compile(
                                "^"
                                        + unit
                                        + "(?:"
                                        + Pattern.quote(RecordLanguage.source(source.ds(), count))
                                        + ")?"
                                        + literal(nouns)
                                        + "(.+?)"
                                        + HOW
                                        + "(.{1,8})$")
                        .matcher(body);
        if (!prefix.matches()) {
            return null;
        }
        String action = stripAction(prefix.group(1));
        if (action == null || !action.isEmpty()) {
            return null;
        }
        Metric measure = total(prefix.group(2));
        var quantity = QuantityUnit.parse(prefix.group(2));
        if (measure == null || quantity == null || quantity.factorTo(QuantityUnit.SECOND) == 0) {
            return null;
        }
        return new Read(List.of(measure), "", true, null, Map.of());
    }

    private @Nullable Read missing(String text) {
        var match =
                Pattern.compile(
                                "^有?"
                                        + HOW
                                        + Pattern.quote(count.unit())
                                        + literal(nouns)
                                        + "(.{0,12}?)"
                                        + WORDS.rx("state.negative")
                                        + "(.{2,16})$")
                        .matcher(text);
        if (!match.matches()) {
            return null;
        }
        var fields =
                source.ds().fields().stream()
                        .filter(f ->
                                f.semanticType() == SemanticType.MEASURE
                                        && !f.calculated()
                                        && f.sensitivity() < 2
                                        && f.sensitivity() <= source.scope().clearance()
                                        && f.alias().equals(source.ds().baseAlias())
                                        && f.description() != null)
                        .filter(f ->
                                isMissingLabel(f.description(), match.group(1), match.group(2)))
                        .toList();
        if (fields.size() != 1) {
            return null;
        }
        var field = fields.getFirst();
        var row =
                new Extra.RowLimit(
                        field.key(),
                        field.description(),
                        RecordLanguage.noun(count),
                        "is_null",
                        BigDecimal.ZERO,
                        "");
        return new Read(List.of(count), "", false, row, Map.of());
    }

    private static boolean isMissingLabel(String description, String actor, String field) {
        String clean = description.split("[：:]", 2)[0];
        if (!actor.isEmpty() && !clean.startsWith(actor)) {
            return false;
        }
        if (clean.equals(actor + field)) {
            return true;
        }
        var forms = WORDS.terms("missing.action");
        if (!forms.contains(field)) {
            return false;
        }
        return forms.stream()
                .anyMatch(name ->
                        clean.equals(actor + name) || actor.isBlank() && clean.endsWith(name));
    }

    /** “是否 + 属性”必须唯一，且映射后的真实成员对当前用户可见。 */
    private @Nullable String booleanValue(String text, Map<String, List<String>> filters) {
        String remainder = text;
        for (Dimension d : source.dimensions()) {
            if (!d.name().startsWith("是否") || d.name().length() < 4) {
                continue;
            }
            String verb = Pattern.quote(d.name().substring(2));
            var status =
                    Pattern.compile(
                                    "("
                                            + WORDS.rx("state.negative")
                                            + "|"
                                            + WORDS.rx("state.positive")
                                            + ")"
                                            + verb
                                            + "的?|"
                                            + verb
                                            + "了")
                            .matcher(text);
            if (!status.find()) {
                continue;
            }
            if (!filters.isEmpty()) {
                return null;
            }
            String marker = Objects.toString(status.group(1), "");
            String value = d.normalize(WORDS.is("state.negative", marker) ? "否" : "是");
            var values =
                    source.queries()
                            .values(
                                    d.key(),
                                    source.ds(),
                                    source.model(),
                                    source.scope(),
                                    List.of(value));
            if (values.isEmpty()
                    || !values.get().complete()
                    || !values.get().values().equals(List.of(value))) {
                return null;
            }
            filters.put(d.key(), List.of(value));
            remainder = status.replaceFirst("");
        }
        return remainder;
    }
}

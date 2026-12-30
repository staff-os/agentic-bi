package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 处理同一数据源的显式列选择，区分分别列指标、筛掉记录和算术运算。 */
record SpokenColumns(Dataset dataset, List<Metric> metrics, SemanticModel model) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final Pattern SEPARATE =
            Pattern.compile(
                    LEXICON.expand("^(.+?)(?:{{column.layout}})(?:列出(?:来)?|{{column.action}})?$"));
    private static final Pattern ONLY =
            Pattern.compile(
                    LEXICON.expand(
                            "^只(?:需要?|{{column.request}})(.+?)[，,；;](?:{{column.hide}})(.+)$"));
    private static final Pattern TOTAL =
            Pattern.compile(
                    LEXICON.expand(
                            "^(.+?)(?:的)?(?:{{column.aggregate}})(?:是|有)?多少(钱|元|[\\p{IsHan}]{1,5})$"));

    List<Metric> select(String text) {
        String body = text.replaceFirst("^(?:请|帮我)?(?:把|将)?", "");
        var source =
                Pattern.compile("^" + Pattern.quote(dataset.name()) + "(?:里面?|中)?的?").matcher(body);
        if (source.find() && body.length() > source.end() && !metricPrefix(body)) {
            body = source.replaceFirst("");
        }
        body = body.replaceFirst("^的", "");
        var original =
                Pattern.compile(
                                "^(.+?)(?:是多少|有多少|多少)?[，,；;](?:先|暂时)?(?:不要|不必|无需|别)(?:扣除|扣掉|减去|扣减)(.+)$")
                        .matcher(body);
        if (original.matches()) {
            return unchanged(original);
        }
        var totalOnly = Pattern.compile("^(.+?)的?(?:合计|总数|总计|总和)(?:是|为)?多少$").matcher(body);
        if (totalOnly.matches()) {
            var m = resolve(totalOnly.group(1));
            if (m != null && additive(m)) {
                return List.of(m);
            }
        }
        var columns = SEPARATE.matcher(body);
        if (columns.matches()) {
            return separate(columns.group(1));
        }
        var only = ONLY.matcher(body);
        if (only.matches()) {
            Metric keep = resolve(only.group(1));
            if (keep != null && distinct(keep, only.group(2))) {
                return List.of(keep);
            }
            return List.of();
        }
        var total = TOTAL.matcher(body);
        if (total.matches()) {
            var metric = resolve(total.group(1));
            String unit = total.group(2).equals("钱") ? "元" : total.group(2);
            if (metric != null && SpokenMetrics.unit(metric).equals(unit) && additive(metric)) {
                return List.of(metric);
            }
        }
        return List.of();
    }

    private List<Metric> unchanged(java.util.regex.Matcher original) {
        var keep = resolve(original.group(1));
        var omit = resolve(original.group(2));
        if (keep != null
                && omit != null
                && !keep.equals(omit)
                && additive(keep)
                && additive(omit)
                && !keep.unit().isBlank()
                && SpokenMetrics.unit(keep).equals(SpokenMetrics.unit(omit))) {
            return List.of(keep);
        }
        return List.of();
    }

    private boolean metricPrefix(String text) {
        return metrics.stream()
                .anyMatch(m ->
                        text.startsWith(m.name())
                                || m.synonyms().stream().anyMatch(text::startsWith));
    }

    List<Metric> separate(String body) {
        String[] requested = body.split("以及|和|与|及|、|，|,", -1);
        if (requested.length < 2 || requested.length > 4 || resolve(body) != null) {
            return List.of();
        }
        List<Metric> selected = new ArrayList<>();
        for (String part : requested) {
            var metric = resolve(part);
            if (metric == null || selected.contains(metric)) {
                return List.of();
            }
            selected.add(metric);
        }
        return List.copyOf(selected);
    }

    private boolean distinct(Metric keep, String omitted) {
        var other = resolve(omitted);
        if (other != null) {
            return !keep.equals(other);
        }
        if (!omitted.matches("金额|总金额|费用|钱数|价格")) {
            return false;
        }
        var aggregation = model.caliber(keep.defaultCaliber()).orElseThrow().aggregation();
        return aggregation != null
                && (aggregation.fn() == AggFunction.COUNT
                        || aggregation.fn() == AggFunction.COUNT_DISTINCT)
                && !"元".equals(SpokenMetrics.unit(keep));
    }

    boolean additive(Metric metric) {
        var caliber = model.caliber(metric.defaultCaliber()).orElseThrow();
        var agg = caliber.aggregation();
        return agg != null
                && (agg.fn() == AggFunction.SUM || agg.fn() == AggFunction.COUNT)
                && caliber.additivity() == io.staffos.semantic.model.Enums.Additivity.ADDITIVE;
    }

    @Nullable Metric resolve(String term) {
        var matches =
                metrics.stream()
                        .filter(m ->
                                m.name().equalsIgnoreCase(term)
                                        || m.synonyms().stream()
                                                .anyMatch(n -> n.equalsIgnoreCase(term)))
                        .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }
}

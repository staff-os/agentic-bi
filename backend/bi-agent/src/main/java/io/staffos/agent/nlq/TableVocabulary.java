package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 仅使用可查询的已发布口径和授权维值，不从问题中拼出字段或物理表。 */
final class TableVocabulary {
    private static final Vocabulary LEXICON = Vocabulary.of("table");

    record Column(
            String field,
            String name,
            String dimension,
            Map<AggFunction, Metric> metrics,
            List<String> aliases) {
        Column {
            metrics = Map.copyOf(metrics);
            aliases = List.copyOf(aliases);
        }

        List<String> labels() {
            return java.util.stream.Stream.concat(
                            java.util.stream.Stream.of(name), aliases.stream())
                    .map(TableVocabulary::normalize)
                    .filter(t -> !t.isBlank())
                    .distinct()
                    .toList();
        }

        boolean measure() {
            return dimension.isEmpty();
        }

        @Nullable Metric metric(AggFunction op) {
            return metrics.get(op);
        }
    }

    record Hit(int start, int end, Column column, String value) {
        boolean entity() {
            return !value.isEmpty();
        }

        boolean overlaps(Hit h) {
            return start < h.end() && end > h.start();
        }
    }

    record Word(String word, Column column, String value) {}

    private static final java.util.regex.Pattern UNIT =
            java.util.regex.Pattern.compile("(?:计量|计价|计数)?单位");

    private final List<Word> words = new ArrayList<>();
    private final List<Column> columns = new ArrayList<>();
    private final Set<String> brief = new LinkedHashSet<>();
    private boolean units;
    private String theme = "";

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", "")
                .replace("的", "")
                .replace("这周", "本周")
                .replace("上星期", "上周")
                .replace("一周", "周");
    }

    static @Nullable TableVocabulary build(SemanticModel model, Dataset ds, Scope scope) {
        return build(model, ds, scope, false);
    }

    static @Nullable TableVocabulary build(
            SemanticModel model, Dataset ds, Scope scope, boolean allowCounts) {
        if (ds.customSql()
                || ds.joins().stream().anyMatch(j -> j.cardinality() == Cardinality.ONE_TO_MANY)
                || !SemanticSearch.visible(model, ds.domain(), scope)) {
            return null;
        }
        var variants = variants(model, ds, scope);
        // 同一字段声明了多种统计方式时才按报表列解析，保留普通业务指标和复合口径的既有路径。
        if (!supported(variants, allowCounts)) {
            return null;
        }
        var dict = new TableVocabulary();
        dict.theme = normalize(ds.name() + "，" + ds.grain());
        for (var field : ds.fields()) {
            if (field.calculated() || field.sensitivity() > scope.clearance()) {
                continue;
            }
            var metrics = new EnumMap<AggFunction, Metric>(AggFunction.class);
            variants.getOrDefault(field.key(), Map.of())
                    .forEach((op, options) -> {
                        if (options.size() == 1) {
                            metrics.put(op, options.getFirst());
                        }
                    });
            String key = field.dimension();
            if (key != null) {
                var dim = model.dimension(key).orElseThrow();
                if (!SemanticSearch.visible(model, dim.domain(), scope)) {
                    continue;
                }
                var col = new Column(field.key(), dim.name(), key, metrics, dim.synonyms());
                dict.columns.add(col);
                dict.units |= UNIT.matcher(col.name().strip()).matches();
                for (var entry : dim.values()) {
                    dict.add(col, entry.value(), entry.value());
                    entry.aliases().forEach(a -> dict.add(col, a, entry.value()));
                }
            } else if (field.semanticType() == SemanticType.MEASURE
                    && field.alias().equals(ds.baseAlias())
                    && !metrics.isEmpty()) {
                var sum = metrics.get(AggFunction.SUM);
                String name = sum == null ? field.description().split("：", 2)[0] : sum.name();
                var col =
                        new Column(
                                field.key(),
                                name,
                                "",
                                metrics,
                                sum == null ? List.of() : sum.synonyms());
                dict.columns.add(col);
                for (String label : labels(col)) {
                    dict.add(col, label, "");
                }
            }
        }
        return dict;
    }

    private static boolean supported(
            Map<String, Map<AggFunction, List<Metric>>> variants, boolean allowCounts) {
        boolean countTable =
                allowCounts
                        && !variants.isEmpty()
                        && variants.values().stream()
                                .allMatch(v -> v.size() == 1 && v.containsKey(AggFunction.COUNT));
        if (!countTable
                && variants.values().stream()
                        .noneMatch(v ->
                                v.containsKey(AggFunction.SUM)
                                        && (v.containsKey(AggFunction.AVG)
                                                || v.containsKey(AggFunction.MAX)
                                                || v.containsKey(AggFunction.MIN)))) {
            return false;
        }
        return true;
    }

    private static Map<String, Map<AggFunction, List<Metric>>> variants(
            SemanticModel model, Dataset ds, Scope scope) {
        Map<String, Map<AggFunction, List<Metric>>> variants = new LinkedHashMap<>();
        for (var metric : model.metrics()) {
            var id = metric.defaultCaliber();
            if (id == null || !SemanticSearch.queryable(model, metric, scope)) {
                continue;
            }
            var c = model.caliber(id).orElseThrow();
            var agg = c.aggregation();
            if (!ds.key().equals(c.dataset()) || agg == null || !c.filters().isEmpty()) {
                continue;
            }
            variants.computeIfAbsent(agg.field(), k -> new EnumMap<>(AggFunction.class))
                    .computeIfAbsent(agg.fn(), k -> new ArrayList<>())
                    .add(metric);
        }
        return variants;
    }

    private void add(Column c, String label, String value) {
        String word = normalize(label);
        if (word.length() >= 2 && (!value.isEmpty() || !word.matches("\\d{1,3}"))) {
            words.add(new Word(word, c, value));
        } else if (word.length() == 1 && value.contains("的") && value.strip().length() == 2) {
            brief.add(word);
        }
    }

    private static final java.util.regex.Pattern DISPLAY_UNIT =
            java.util.regex.Pattern.compile("\\(([^()]{1,24})\\)$");

    /** 完整列名和显式别名优先，仅移除可由计量语法验证的尾部单位，不改变时间、总量或净额口径。 */
    private static Set<String> labels(Column column) {
        var names = new LinkedHashSet<>(column.labels());
        for (String name : column.labels()) {
            var suffix = DISPLAY_UNIT.matcher(name);
            if (suffix.find() && MetricQuantity.parse(suffix.group(1)) != null) {
                names.add(name.substring(0, suffix.start()));
            }
        }
        return names;
    }

    /** 归一化时去掉了「的」、只剩一个字的维值，例如品牌「美的」。单字容易误配，只用来发现漏读。 */
    Set<String> brief() {
        return Set.copyOf(brief);
    }

    /** 有单位列时，各条记录的数量可能单位不同，不能直接相加。 */
    boolean units() {
        return units;
    }

    /** 数据集的名称和粒度说明。问题里提到「快递公司」而这份数据就是快递公司时，不是额外的条件。 */
    String theme() {
        return theme;
    }

    List<Column> columns() {
        return List.copyOf(columns);
    }

    List<Word> words() {
        return List.copyOf(words);
    }

    List<Column> dimensions() {
        return columns.stream().filter(c -> !c.measure()).toList();
    }

    // 先匹配长词。相同片段对应不同列时不依赖遍历顺序猜测。
    List<Hit> hits(String text) {
        var all = new ArrayList<Hit>();
        for (var w : words) {
            for (int i = text.indexOf(w.word());
                    i >= 0;
                    i = text.indexOf(w.word(), i + w.word().length())) {
                int end = i + w.word().length();
                if (Character.isDigit(w.word().charAt(0))
                        && i > 0
                        && Character.isDigit(text.charAt(i - 1))) {
                    continue;
                }
                if (Character.isDigit(w.word().charAt(w.word().length() - 1))
                        && end < text.length()
                        && Character.isDigit(text.charAt(end))) {
                    continue;
                }
                all.add(new Hit(i, end, w.column(), w.value()));
            }
        }
        all.sort(Comparator.comparingInt(h -> h.start() - h.end()));
        List<Hit> selected = new ArrayList<>();
        for (var hit : all) {
            if (selected.stream()
                            .noneMatch(h ->
                                    h.overlaps(hit)
                                            && (h.start() != hit.start() || h.end() != hit.end()))
                    && !selected.contains(hit)) {
                selected.add(hit);
            }
        }
        selected.sort(Comparator.comparingInt(Hit::start));
        return selected;
    }
}

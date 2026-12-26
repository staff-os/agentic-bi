package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 一行就是一次业务发生的数据集，例如订单、工单。只有存在无筛选的记录计数指标时才成立，日汇总表不在其中。
 *
 * @param count 记录数指标
 * @param nouns 一条记录的叫法，由记录数指标的名称和同义词得到
 * @param measures 可以逐条比较的数值字段
 */
record RecordTable(Dataset dataset, String count, List<String> nouns, List<Measure> measures) {
    private static final int MAX_COLUMNS = 10;
    private static final int MAX_NOUN = 12;

    /**
     * 数值字段。
     *
     * @param sum 对该字段求和且可以逐条展示的指标
     */
    record Measure(String field, List<String> names, String unit, @Nullable String sum) {}

    static List<RecordTable> of(SemanticModel model, Scope scope) {
        List<RecordTable> out = new ArrayList<>();
        Map<String, List<Metric>> byDataset = new LinkedHashMap<>();
        for (Metric m : model.metrics()) {
            MetricCaliber c = caliber(model, m);
            if (c != null && !c.isComposite() && SemanticSearch.queryable(model, m, scope)) {
                byDataset.computeIfAbsent(c.dataset(), k -> new ArrayList<>()).add(m);
            }
        }
        byDataset.forEach((key, metrics) -> {
            Dataset ds = model.dataset(key).orElseThrow();
            for (Metric m : metrics) {
                MetricCaliber c = java.util.Objects.requireNonNull(caliber(model, m));
                var a = c.aggregation();
                if (a != null
                        && a.fn() == AggFunction.COUNT
                        && c.filters().isEmpty()
                        && ds.field(a.field())
                                .filter(f ->
                                        f.semanticType() == SemanticType.IDENTIFIER
                                                || f.semanticType() == SemanticType.TIME
                                                        && f.key().equals(ds.timeField())
                                                        && m.name().endsWith("记录数")
                                                || f.semanticType() == SemanticType.DIMENSION
                                                        && f.sensitivity() == 0
                                                        && f.description() != null
                                                        && f.description()
                                                                .matches(
                                                                        "(?i)(?:.+编号|.+单号|合同号|流水号|[a-z][a-z0-9_]*_id)"))
                                .isPresent()) {
                    List<String> nouns = nouns(m, ds);
                    if (!nouns.isEmpty()) {
                        out.add(
                                new RecordTable(
                                        ds, m.key(), nouns, measures(ds, metrics, model, scope)));
                    }
                    break;
                }
            }
        });
        return out;
    }

    private static @Nullable MetricCaliber caliber(SemanticModel model, Metric m) {
        String id = m.defaultCaliber();
        return id == null ? null : model.caliber(id).orElse(null);
    }

    /** 「充电订单数」说明一条记录是一个充电订单。 */
    private static List<String> nouns(Metric m, Dataset ds) {
        Set<String> out = new LinkedHashSet<>();
        List<String> names = new ArrayList<>(List.of(m.name()));
        names.addAll(m.synonyms());
        for (String name : names) {
            String own = name.substring(name.lastIndexOf('·') + 1);
            if (own.matches(".*(?:数量|数)$")) {
                String noun = own.replaceFirst("(?:数量|数)$", "");
                if (noun.length() >= 2) {
                    out.add(noun);
                }
            }
        }
        // 「借阅登记」这份数据的记录数叫「借阅数」，两种叫法说的是同一种记录。
        String name = ds.name().strip();
        if (name.length() <= MAX_NOUN && out.stream().anyMatch(name::startsWith)) {
            out.add(name);
        }
        return out.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    /** 只有字段名明确带单位时才允许口语省略单位后缀。 */
    private static String unitOf(String described, Set<String> names) {
        for (String suffix : List.of("分钟", "天数", "秒数", "评分")) {
            if (described.endsWith(suffix) && described.length() > suffix.length() + 1) {
                names.add(described.substring(0, described.length() - suffix.length()));
                return switch (suffix) {
                    case "天数" -> "天";
                    case "秒数" -> "秒";
                    case "评分" -> "分";
                    default -> suffix;
                };
            }
        }
        return "";
    }

    private static List<Measure> measures(
            Dataset ds, List<Metric> metrics, SemanticModel model, Scope scope) {
        List<Measure> out = new ArrayList<>();
        for (DatasetField f : ds.fields()) {
            if (f.semanticType() != SemanticType.MEASURE || f.sensitivity() > scope.clearance()) {
                continue;
            }
            Set<String> names = new LinkedHashSet<>();
            String described = f.description().split("[：:]", 2)[0].strip();
            if (described.length() >= 2 && described.length() <= 16) {
                names.add(described);
            }
            String unit = "";
            String sum = null;
            for (Metric m : metrics) {
                MetricCaliber c = java.util.Objects.requireNonNull(caliber(model, m));
                var a = c.aggregation();
                if (a == null || !a.field().equals(f.key()) || !c.filters().isEmpty()) {
                    continue;
                }
                if (a.fn() == AggFunction.SUM) {
                    names.add(m.name().substring(m.name().lastIndexOf('·') + 1));
                    names.addAll(m.synonyms());
                    // 内部字段可以作条件，但和编译器一致，不逐条展示。
                    sum = f.calculated() || f.sensitivity() > 0 ? null : m.key();
                }
                if (a.fn() == AggFunction.SUM || a.fn() == AggFunction.AVG) {
                    unit = m.unit();
                }
            }
            if (unit.isEmpty()) {
                unit = unitOf(described, names);
            }
            if (!names.isEmpty()) {
                out.add(new Measure(f.key(), List.copyOf(names), unit, sum));
            }
        }
        // 表里只有一个金额时，「金额超过50万的合同」说的就是它。
        List<Measure> money =
                out.stream()
                        .filter(x -> x.names().stream().anyMatch(n -> n.endsWith("金额")))
                        .toList();
        if (money.size() == 1 && !money.getFirst().names().contains("金额")) {
            Measure only = money.getFirst();
            List<String> names = new ArrayList<>(only.names());
            names.add("金额");
            out.set(out.indexOf(only), new Measure(only.field(), names, only.unit(), only.sum()));
        }
        return out;
    }

    /** 所有指标都取自这个数据集。 */
    boolean holds(List<String> metrics, SemanticModel model) {
        return !metrics.isEmpty()
                && metrics.stream()
                        .allMatch(m -> model.datasetsOf(m).equals(List.of(dataset.key())));
    }

    /** 逐条列出时带上的维度和度量；没有可直接展示的度量时返回 null。敏感字段不进入明细。 */
    Extra.@Nullable Detail detail(List<String> metrics, SemanticModel model, Scope scope) {
        String measure =
                measures.stream()
                        .map(Measure::sum)
                        .filter(java.util.Objects::nonNull)
                        .filter(metrics::contains)
                        .findFirst()
                        .orElse(null);
        if (measure == null && metrics.equals(List.of(count))) {
            measure =
                    measures.stream()
                            .map(Measure::sum)
                            .filter(java.util.Objects::nonNull)
                            .findFirst()
                            .orElse(null);
        }
        if (measure == null) {
            return null;
        }
        List<String> columns =
                dataset.fields().stream()
                        .filter(f -> f.dimension() != null && f.sensitivity() == 0)
                        .filter(f -> f.semanticType() != SemanticType.TIME)
                        .map(DatasetField::dimension)
                        .filter(d ->
                                model.dimension(d)
                                        .filter(x ->
                                                SemanticSearch.visible(model, x.domain(), scope))
                                        .isPresent())
                        .distinct()
                        .limit(MAX_COLUMNS)
                        .toList();
        return new Extra.Detail(columns, measure);
    }
}

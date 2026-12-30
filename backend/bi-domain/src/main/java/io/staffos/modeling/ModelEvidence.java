package io.staffos.modeling;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.AutoModeler.BusinessField;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 在展示之前核对同一主表的候选。名称冲突时保留列键和依据，不允许选择任一同名聚合。 */
final class ModelEvidence {
    private static final Vocabulary TERMS = Vocabulary.of("measures");

    private ModelEvidence() {}

    static boolean snapshot(DatasetSpec draft, List<BusinessField> fields) {
        if (TERMS.pattern("snapshot.name").matcher(draft.name()).find()) {
            return true;
        }
        return fields.stream()
                .anyMatch(f ->
                        !f.protectedField()
                                && TERMS.terms("snapshot.time").stream()
                                        .anyMatch(f.name()::endsWith));
    }

    static List<MetricSpec> unambiguous(List<MetricSpec> proposals, List<String> warnings) {
        var groups =
                proposals.stream()
                        .collect(Collectors.groupingBy(m -> MetricAliases.normalized(m.name())));
        Set<String> blocked = new HashSet<>();
        for (var group : groups.values()) {
            if (group.size() < 2) {
                continue;
            }
            for (var metric : group) {
                blocked.add(field(metric));
            }
            String alternatives =
                    group.stream()
                            .map(m ->
                                    field(m) + "（" + (m.unit().isBlank() ? "缺单位" : m.unit()) + "）")
                            .collect(Collectors.joining("、"));
            warnings.add(
                    "已阻止：「" + group.getFirst().name() + "」对应多列 " + alternatives + "。请先区分名称和业务范围。");
        }
        return proposals.stream().filter(m -> !blocked.contains(field(m))).toList();
    }

    static List<BusinessField> explain(
            List<BusinessField> fields,
            List<MetricSpec> metrics,
            DatasetSpec draft,
            DataSourceRecord source,
            TableMeta table) {
        var selected = metrics.stream().collect(Collectors.groupingBy(ModelEvidence::field));
        var columns =
                table.columns().stream()
                        .collect(
                                Collectors.toMap(
                                        c -> c.name().toLowerCase(Locale.ROOT),
                                        c -> Objects.toString(c.remarks(), ""),
                                        (l, r) -> l));
        return fields.stream()
                .map(f -> {
                    var candidates = selected.getOrDefault(f.key(), List.of());
                    if (f.protectedField() || candidates.isEmpty()) {
                        return f;
                    }
                    var original = draft.field(f.key()).orElseThrow();
                    var first = candidates.getFirst();
                    String evidence = origin(original, source, columns) + " · " + scale(first);
                    return new BusinessField(
                            f.key(),
                            f.name(),
                            f.role(),
                            f.dimension(),
                            f.reason() + "。" + evidence,
                            f.protectedField(),
                            f.rename(),
                            f.dataType(),
                            f.nullable(),
                            f.primaryPosition());
                })
                .toList();
    }

    private static String field(MetricSpec m) {
        return Objects.requireNonNull(m.aggregation()).field();
    }

    private static String origin(
            DatasetSpec.FieldSpec field, DataSourceRecord source, Map<String, String> columns) {
        String version = "来源版本 " + source.version() + " · ";
        if (source.type() != DataSourceType.FILE) {
            return version + "目录";
        }
        if (SourceDictionary.present(field)) {
            return version + "来源字典";
        }
        if (!field.description().isBlank()) {
            return version + "字段说明与表头";
        }
        String header = columns.getOrDefault(field.column().toLowerCase(Locale.ROOT), "");
        return version + (FileMeasure.split(header).unit().isBlank() ? "字段与粒度" : "原表头");
    }

    private static String scale(MetricSpec metric) {
        if (PriceBasis.isRate(metric)) {
            return "非可加单价 · " + metric.unit() + " · 需配套同粒度数量";
        }
        var fn = Objects.requireNonNull(metric.aggregation()).function();
        if (fn == AggFunction.COUNT || fn == AggFunction.COUNT_DISTINCT) {
            return (fn == AggFunction.COUNT ? "记录计数" : "非空编号去重") + " · " + metric.unit();
        }
        var unit = UnitEvidence.of(metric.unit());
        if (unit != null) {
            return unit.explain();
        }
        return metric.unit().isEmpty() ? "单位待核实" : "原单位 · " + metric.unit();
    }
}

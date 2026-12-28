package io.staffos.modeling;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.query.protocol.QuantityUnit;
import io.staffos.semantic.model.CountUnit;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 单价的配套数量必须有独立来源证据。不从单价反推数量列的单位，也不信任客户端改写的指标单位。 */
record QuantityProof(DataSourceRecord source, TableMeta table, DatasetSpec draft) {
    /** 只把经当前来源核实的数量列及其原始单位带入编译快照，不复制表头、声明或原值。 */
    static Map<String, List<String>> verifiedUnits(
            DataSourceRecord source, DatasetSpec draft, List<TableMeta> tables) {
        var matched =
                tables.stream()
                        .filter(t -> t.name().equalsIgnoreCase(draft.base().table()))
                        .toList();
        if (matched.size() != 1) {
            return Map.of();
        }
        var proof = new QuantityProof(source, matched.getFirst(), draft);
        var prices = draft.metrics().stream().filter(PriceBasis::isRate).toList();
        Map<String, List<String>> verified = new LinkedHashMap<>();
        for (var amount : draft.metrics()) {
            var agg = amount.aggregation();
            if (agg != null && prices.stream().anyMatch(p -> proof.matches(p, amount))) {
                verified.computeIfAbsent(agg.field(), key -> new ArrayList<>()).add(amount.unit());
            }
        }
        return verified;
    }

    boolean matches(MetricSpec price, MetricSpec amount) {
        var agg = amount.aggregation();
        if (agg == null
                || agg.function() != AggFunction.SUM
                || PerUnitMeasure.invalidSum(draft, table, amount)
                || amount.additivity() != Additivity.ADDITIVE
                || !amount.filters().isEmpty()
                || price.aggregation() == null
                || Objects.equals(
                        agg.field(), Objects.requireNonNull(price.aggregation()).field())) {
            return false;
        }
        var f = draft.field(agg.field()).orElse(null);
        if (f == null
                || !PriceBasis.available(draft, f)
                || !FieldInference.numeric(f.dataType().toUpperCase(java.util.Locale.ROOT))) {
            return false;
        }
        try {
            String expected = PriceBasis.parse(price.name(), price.unit()).basis();
            return PriceBasis.compatible(amount.unit(), expected) && evidenced(f, amount);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private boolean evidenced(FieldSpec field, MetricSpec amount) {
        String header = UnitClaims.header(table, field);
        if (!table.columns().stream()
                .anyMatch(c ->
                        c.name().equalsIgnoreCase(field.column())
                                && c.dataType().equalsIgnoreCase(field.dataType())
                                && !ModelConcepts.sensitive(c))) {
            return false;
        }
        if (SourceDictionary.present(field)) {
            if (source.type() != DataSourceType.FILE || !FileGrain.current(source, draft, amount)) {
                return false;
            }
            var dictionary = SourceDictionary.read(source, field);
            var verified = dictionary.resolve(field, header);
            return dictionary.basis().isEmpty()
                    && !MetricIdeas.blocksSum(verified.name())
                    && UnitEvidence.same(verified.unit(), amount.unit());
        }
        if (!UnitClaims.agree(
                        amount.unit(), header, field.column(), field.name(), field.description())
                || MetricIdeas.blocksSum(header)) {
            return false;
        }
        String unit = originalUnit(header);
        if (unit.isBlank() && source.type() != DataSourceType.FILE) {
            unit = originalUnit(field.column());
        }
        return !unit.isBlank() && UnitEvidence.same(unit, amount.unit());
    }

    private static String originalUnit(String header) {
        var label = FileMeasure.split(header);
        if (!label.unit().isBlank()) {
            return label.unit();
        }
        String name = label.name().replaceFirst("数$", "");
        if (name.isBlank()) {
            return "";
        }
        if (name.endsWith("人次")) {
            return "人次";
        }
        for (String suffix : List.of("小时", "分钟", "秒")) {
            if (name.endsWith(suffix) && QuantityUnit.parse(suffix) != null) {
                return suffix;
            }
        }
        String counter = name.substring(name.length() - 1);
        return label.name().endsWith("数") && CountUnit.recognized(counter) ? counter : "";
    }
}

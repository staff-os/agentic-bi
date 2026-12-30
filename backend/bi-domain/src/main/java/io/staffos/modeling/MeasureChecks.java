package io.staffos.modeling;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** 保存候选后仍可能改变表头、字段说明或编辑单位。发布核验仅依据真实列和本次草稿，不继承预览结论。 */
final class MeasureChecks {
    private MeasureChecks() {}

    static void validate(
            DataSourceService sources,
            DataSourceRecord source,
            DatasetSpec draft,
            @Nullable DatasetSpec previous,
            List<TableMeta> tables,
            List<Issue> issues) {
        if (draft.base().customSql()) {
            return;
        }
        var base =
                tables.stream()
                        .filter(t -> t.name().equalsIgnoreCase(draft.base().table()))
                        .toList();
        if (base.size() != 1) {
            return;
        }
        for (var metric : draft.metrics()) {
            if (PerUnitMeasure.invalidSum(draft, base.getFirst(), metric)) {
                issues.add(
                        Issue.error("metric:" + metric.key(), "每单位的用时、用量或均值不能直接求和。请先核对记录粒度与实际数量。"));
                continue;
            }
            var agg = metric.aggregation();
            if (agg == null) {
                continue;
            }
            var field = draft.field(agg.field()).orElse(null);
            if (field == null
                    || field.calculated()
                    || !draft.base().alias().equals(field.alias())) {
                continue;
            }
            if (metric.fileEvidence() != null
                    && StockSnapshot.marked(UnitClaims.header(base.getFirst(), field))) {
                if (!validStock(sources, source, draft, base.getFirst(), field, metric)) {
                    issues.add(
                            Issue.error("metric:" + metric.key(), "库存建议必须按期末核算，并复查快照日期、对象键和计量单位。"));
                }
                continue;
            }
            if (agg.function() == AggFunction.SUM
                    && EventAttendance.claimed(UnitClaims.header(base.getFirst(), field), metric)) {
                if (!EventAttendance.verified(
                        sources, source, draft, base.getFirst(), field, metric)) {
                    issues.add(
                            Issue.error(
                                    "metric:" + metric.key(),
                                    "人次合计需要明确的事件明细、完整且唯一的事件编号，以及逐行非负整数人数。"));
                }
                continue;
            }
            if (!PriceBasis.isRate(metric)
                    && previous != null
                    && previous.metric(metric.key()).filter(metric::equals).isPresent()
                    && previous.field(field.key()).filter(field::equals).isPresent()) {
                continue;
            }
            var problem = problem(source, draft, base.getFirst(), field, metric, agg.function());
            if (problem != null) {
                issues.add(Issue.error("metric:" + metric.key(), problem));
            }
        }
    }

    private static boolean validStock(
            DataSourceService sources,
            DataSourceRecord source,
            DatasetSpec draft,
            TableMeta table,
            FieldSpec field,
            MetricSpec metric) {
        String header = UnitClaims.header(table, field);
        var label = FileMeasure.read(field.name(), header, field.description());
        var aggregation = metric.aggregation();
        return source.type() == io.staffos.datasource.DataSourceType.FILE
                && !protectedField(table, field)
                && metric.additivity() == io.staffos.semantic.model.Enums.Additivity.SEMI_ADDITIVE
                && aggregation != null
                && aggregation.function() == AggFunction.SUM
                && label != null
                && UnitEvidence.same(label.unit(), metric.unit())
                && StockSnapshot.supported(field, header, label.name(), metric.unit())
                && FileGrain.current(source, draft, metric)
                && StockSnapshot.ready(draft, table, List.of(), source, sources);
    }

    private static @Nullable String problem(
            DataSourceRecord source,
            DatasetSpec draft,
            TableMeta table,
            FieldSpec field,
            MetricSpec metric,
            AggFunction function) {
        String header = UnitClaims.header(table, field);
        if (function == AggFunction.SUM && unsafeSum(header, metric, field)) {
            return "原始字段的计算口径与求和冲突，请核实计量方式。";
        }
        if (metric.fileEvidence() != null && protectedField(table, field)) {
            return "该字段已受保护或不可见，请移除旧建议后重新核对权限。";
        }
        if (PriceBasis.isRate(metric)
                || PriceBasis.mentionsPrice(header)
                || PriceBasis.mentionsPrice(field.name())
                || PriceBasis.mentionsPrice(field.description())) {
            try {
                var declaration =
                        SourceDictionary.present(field)
                                ? SourceDictionary.read(source, field)
                                : null;
                if (!PriceBasis.current(
                        new QuantityProof(source, table, draft),
                        field,
                        metric,
                        header,
                        declaration)) {
                    return "单价、计价基准或对应数量不可核实，请确认同一明细的单位与时间。";
                }
            } catch (IllegalArgumentException invalid) {
                return "单价的来源字典需要重新核对。";
            }
            return null;
        }
        if (function != AggFunction.SUM && function != AggFunction.AVG) {
            return null;
        }
        String note = SourceDictionary.present(field) ? "" : field.description();
        String unit = metric.unit();
        if (!UnitClaims.agree(unit, header, field.name(), note, field.column())) {
            return "计量单位、币种或倍率与来源字段冲突，请核对后再发布。";
        }
        if (metric.fileEvidence() != null
                && !FieldInference.numeric(field.dataType().toUpperCase(Locale.ROOT))) {
            return "原始字段不再是数值列，不能采用该聚合。";
        }
        return null;
    }

    private static boolean unsafeSum(String header, MetricSpec metric, FieldSpec field) {
        return metric.additivity() == io.staffos.semantic.model.Enums.Additivity.ADDITIVE
                && MetricIdeas.blocksSum(header)
                && (metric.fileEvidence() != null
                        || !FileMeasure.split(header)
                                .name()
                                .equals(FileMeasure.split(field.name()).name()));
    }

    private static boolean protectedField(TableMeta table, FieldSpec field) {
        return field.hidden()
                || field.sensitivity() >= 2
                || field.suspectedSensitive()
                || FieldInference.fileSensitivity(field.name()) >= 2
                || table.columns().stream()
                        .filter(c -> c.name().equalsIgnoreCase(field.column()))
                        .anyMatch(ModelConcepts::sensitive);
    }
}

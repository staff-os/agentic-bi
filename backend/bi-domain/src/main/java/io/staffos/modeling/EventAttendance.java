package io.staffos.modeling;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 人是单次事件的计数单位；人次只能由管理员显式定义为按事件逐行求和，不能从单位换算得出。 */
final class EventAttendance {
    private static final Vocabulary TERMS = Vocabulary.of("measures");

    private static final Pattern STOCK = TERMS.pattern("attendance.excluded");
    private static final Pattern DECLARED_EVENT =
            Pattern.compile(
                    TERMS.rx("attendance.row")
                            + "[^，,；;。\\r\\n]{0,20}?"
                            + TERMS.rx("attendance.event"));

    private EventAttendance() {}

    static boolean claimed(String header, MetricSpec metric) {
        return "人次".equals(metric.unit()) && FileMeasure.split(header).name().endsWith("人数");
    }

    static boolean verified(
            DataSourceService sources,
            DataSourceRecord source,
            DatasetSpec draft,
            TableMeta table,
            FieldSpec field,
            MetricSpec metric) {
        if (source.type() != DataSourceType.FILE
                || !table.name().equalsIgnoreCase("uploaded_data")
                || !manual(draft, table, field, metric)
                || !detail(draft)) {
            return false;
        }
        var anchors =
                draft.metrics().stream()
                        .filter(m -> m.filters().isEmpty() && m.additivity() == Additivity.ADDITIVE)
                        .map(MetricSpec::aggregation)
                        .filter(java.util.Objects::nonNull)
                        .filter(agg -> agg.function() == AggFunction.COUNT)
                        .map(agg -> draft.field(agg.field()))
                        .flatMap(java.util.Optional::stream)
                        .filter(f -> eventKey(draft, table, f))
                        .toList();
        String time = draft.timeField();
        return anchors.size() == 1
                && time != null
                && counts(
                        sources,
                        source,
                        anchors.getFirst().column(),
                        field.column(),
                        draft.field(time).orElseThrow().column());
    }

    private static boolean manual(
            DatasetSpec draft, TableMeta table, FieldSpec field, MetricSpec metric) {
        if (metric.fileEvidence() != null
                || !metric.filters().isEmpty()
                || metric.additivity() != Additivity.ADDITIVE
                || !PriceBasis.available(draft, field)
                || !FieldInference.numeric(field.dataType().toUpperCase(java.util.Locale.ROOT))) {
            return false;
        }
        String header = UnitClaims.header(table, field);
        var raw = FileMeasure.split(header);
        String label = raw.name();
        return raw.unit().equals("人")
                && label.length() >= 4
                && label.endsWith("人数")
                && !TERMS.pattern("attendance.invalid").matcher(label).find()
                && field.name().equals(header)
                && metric.name().equals(label.substring(0, label.length() - 2) + "人次")
                && !STOCK.matcher(header + " " + field.description() + " " + metric.description())
                        .find()
                && UnitClaims.agree("人", header, field.description(), field.column());
    }

    private static boolean detail(DatasetSpec draft) {
        if (draft.grain().isBlank()
                || !DECLARED_EVENT.matcher(draft.grain()).find()
                || !draft.joins().isEmpty()
                || FieldNames.summary(draft.name())
                || FieldNames.master(draft.name())
                || STOCK.matcher(draft.name() + " " + draft.grain() + " " + draft.description())
                        .find()) {
            return false;
        }
        return draft.fields().stream()
                .noneMatch(f -> f.role() == SemanticType.TIME && STOCK.matcher(f.name()).find());
    }

    private static boolean eventKey(DatasetSpec draft, TableMeta table, FieldSpec f) {
        return !f.hidden()
                && !f.calculated()
                && f.sensitivity() == 0
                && !f.suspectedSensitive()
                && f.alias().equals(draft.base().alias())
                && (f.role() == SemanticType.DIMENSION || f.role() == SemanticType.IDENTIFIER)
                && f.name().equals(UnitClaims.header(table, f))
                && FieldNames.entity(f.name()).length() >= 2
                && FieldInference.fileSensitivity(f.name()) == 0
                && FileGrain.identifier(f.name())
                && FileGrain.recordIdentity(draft, f.name());
    }

    private static boolean counts(
            DataSourceService sources,
            DataSourceRecord source,
            String id,
            String field,
            String time) {
        // 仅接受文件加载器生成的物理列名。只返回本批次的三个计数，绝不提取标识或人数原值。
        if (!id.matches("field_[1-9][0-9]*")
                || !field.matches("field_[1-9][0-9]*")
                || !time.matches("field_[1-9][0-9]*")
                || field.equals(id)) {
            return false;
        }
        String sql =
                "SELECT COUNT(*),COUNT(DISTINCT "
                        + id
                        + "),SUM(CASE WHEN "
                        + time
                        + " IS NOT NULL AND "
                        + field
                        + " IS NOT NULL AND "
                        + field
                        + ">=0 AND "
                        + field
                        + "=FLOOR("
                        + field
                        + ") THEN 1 ELSE 0 END) FROM uploaded_data";
        try {
            var row =
                    sources.select(source.tenant(), source.key(), sql, List.of(), Map.of(), 1)
                            .rows()
                            .getFirst();
            long total = Long.parseLong(row.getFirst().toString());
            return total > 0
                    && total == Long.parseLong(row.get(1).toString())
                    && total == Long.parseLong(row.get(2).toString())
                    && source.version() == sources.get(source.tenant(), source.key()).version();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}

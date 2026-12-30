package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.FieldInference;
import io.staffos.modeling.SpecCompiler;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.springframework.web.multipart.MultipartFile;

/** 同一份文件的结构检查与临时建模。表头只用作显示名，物理字段均由服务端生成。 */
record QuestionSheet(
        String name, FileSources.Sheet data, TableMeta table, FieldInference.Result inferred) {
    private static final String DOMAIN = "question_file";
    private static final SemanticModel EMPTY =
            SemanticModel.builder()
                    .domains(List.of(new Domain(DOMAIN, "本次上传", "", List.of(), null)))
                    .build();

    static String select(MultipartFile file, String sheet, List<FileParser.SheetOption> sheets) {
        String name = Objects.toString(file.getOriginalFilename(), "").toLowerCase(Locale.ROOT);
        if (name.endsWith(".xlsx") || name.endsWith(".xls")) {
            if (sheets.isEmpty()) {
                throw invalid("工作簿中没有可用的工作表");
            }
            if (sheet.isEmpty() && sheets.size() == 1) {
                return sheets.getFirst().name();
            }
            if (sheet.isBlank() || sheets.stream().noneMatch(s -> s.name().equals(sheet))) {
                throw invalid("请选择可见且有数据的工作表");
            }
        } else if (!sheet.isEmpty() || !name.matches(".*\\.(csv|txt|tsv)")) {
            throw invalid("请上传 Excel、CSV 或用制表符分列的 TXT、TSV 文件");
        }
        return sheet;
    }

    static QuestionSheet read(Scope scope, MultipartFile file, String tab, String key) {
        var data = FileSources.questionSheet(file, tab);
        String name = FileSources.shortName(Objects.requireNonNull(file.getOriginalFilename()));
        return from(scope, name + (tab.isEmpty() ? "" : " · " + tab), data, key);
    }

    /** 调整时从已保留的数据重新推断。表头已清空的列不能再用于取数。 */
    static QuestionSheet from(Scope scope, String name, FileSources.Sheet data, String key) {
        var columns = new ArrayList<TableMeta.Column>();
        var types = Objects.requireNonNull(data.types());
        for (int i = 0; i < data.labels().size(); i++) {
            String label = data.labels().get(i);
            int sensitivity = FieldInference.fileSensitivity(label);
            if (label.isEmpty() || sensitivity >= 2 || sensitivity > scope.clearance()) {
                continue;
            }
            columns.add(new TableMeta.Column("field_" + (i + 1), types.get(i), true, false, label));
        }
        var table = new TableMeta("public", "uploaded_data", "TABLE", "", columns);
        var inferred =
                FieldInference.infer(
                        table, DataSourceType.FILE, "f", Set.of(), Set.of(), EMPTY, List.of(), key);
        return new QuestionSheet(name, data, table, inferred);
    }

    List<FieldSpec> fields(SemanticType role) {
        return inferred.fields().stream().filter(f -> f.role() == role && !f.hidden()).toList();
    }

    /** 保留列号与行数，未选用的数值、日期及排除列在写入前清空。 */
    FileSources.Sheet retained(DatasetSpec spec) {
        var columns =
                spec.fields().stream()
                        .map(FieldSpec::column)
                        .collect(java.util.stream.Collectors.toSet());
        var labels = new ArrayList<>(data.labels());
        var omitted = new ArrayList<Integer>();
        for (int i = 0; i < labels.size(); i++) {
            if (!columns.contains("field_" + (i + 1))) {
                omitted.add(i);
                labels.set(i, "");
            }
        }
        if (omitted.isEmpty()) {
            return data;
        }
        List<List<String>> rows = new ArrayList<>();
        for (var row : data.rows()) {
            var values = new ArrayList<>(row);
            omitted.forEach(i -> values.set(i, ""));
            rows.add(values);
        }
        return new FileSources.Sheet(labels, rows, data.types());
    }

    /** 仅允许用户明确选中的列及聚合。记录数使用独立的非空标记，任何业务列为空都不丢行。 */
    DatasetSpec spec(String key, String timeField, List<String> measures) {
        if (!timeField.isEmpty()
                && fields(SemanticType.TIME).stream().noneMatch(f -> f.key().equals(timeField))) {
            throw invalid("请重新选择日期列");
        }
        var fields = new ArrayList<>(fields(SemanticType.DIMENSION));
        fields.addAll(
                fields(SemanticType.TIME).stream().filter(f -> f.key().equals(timeField)).toList());
        var metrics = new ArrayList<MetricSpec>();
        var used = new HashSet<String>();
        for (String selection : measures) {
            String[] parts = selection.split(":", -1);
            if (parts.length != 2 || !used.add(parts[0])) {
                throw invalid("每个数值列只能选择一种汇总方式");
            }
            var field =
                    fields(SemanticType.MEASURE).stream()
                            .filter(f -> f.key().equals(parts[0]))
                            .findFirst()
                            .orElseThrow(() -> invalid("请重新选择数值列"));
            String prefix =
                    switch (parts[1]) {
                        case "SUM" -> "";
                        case "AVG" -> "平均";
                        case "MIN" -> "最小";
                        case "MAX" -> "最大";
                        default -> throw invalid("不支持该汇总方式");
                    };
            fields.add(field);
            metrics.add(metric(key, field, prefix + field.name(), AggFunction.valueOf(parts[1])));
        }
        var marker =
                new FieldSpec(
                        "file_row",
                        "f",
                        "file_row",
                        "INTEGER",
                        SemanticType.IDENTIFIER,
                        "文件行",
                        "",
                        0,
                        false,
                        null,
                        false,
                        null);
        fields.add(marker);
        metrics.add(metric(key, marker, "记录数", AggFunction.COUNT));
        if (metrics.stream().map(m -> m.name().toLowerCase(Locale.ROOT)).distinct().count()
                != metrics.size()) {
            throw invalid("汇总后出现重名指标，请调整列名或汇总方式");
        }
        return new DatasetSpec(
                key,
                name,
                "",
                DOMAIN,
                "upload:" + key,
                "文件行",
                "",
                new DatasetSpec.TableRef(table.name(), "f"),
                List.of(),
                timeField,
                fields,
                inferred.dimensions(),
                metrics,
                List.of(),
                List.of());
    }

    private static MetricSpec metric(String key, FieldSpec field, String name, AggFunction fn) {
        boolean count = fn == AggFunction.COUNT;
        return new MetricSpec(
                key + "_" + field.key(),
                name,
                count ? List.of("行数", "记录条数") : List.of(),
                fn + "(" + field.name() + ")",
                new DatasetSpec.AggSpec(fn, field.key()),
                null,
                null,
                List.of(),
                count || fn == AggFunction.SUM ? Additivity.ADDITIVE : Additivity.NON_ADDITIVE,
                count ? "条" : "",
                "number",
                null,
                null);
    }

    static SemanticModel model(Scope scope, DatasetSpec spec, TableMeta table, LocalDate date) {
        return SpecCompiler.apply(
                        EMPTY.toBuilder(),
                        EMPTY,
                        spec,
                        null,
                        DataSourceType.FILE,
                        List.of(table),
                        scope.tenant(),
                        scope.userId(),
                        date)
                .build()
                .forTenant(scope.tenant());
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }
}

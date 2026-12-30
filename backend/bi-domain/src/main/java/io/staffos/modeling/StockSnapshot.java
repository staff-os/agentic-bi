package io.staffos.modeling;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.semantic.model.CountUnit;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 只识别同一快照日可合计的实物存量。期初、流量、警戒值和派生值不能充当期末数。 */
final class StockSnapshot {
    private static final Vocabulary TERMS = Vocabulary.of("measures");

    private StockSnapshot() {}

    /** 只接受完整的存量词与数量词组合。标识符不能证明具体计件单位。 */
    static boolean conventional(DatasetSpec d, FieldSpec f, String title) {
        return raw(d, f)
                && (stockCount(f.column()) || stockCount(title))
                && d.timeField() != null
                && d.field(d.timeField())
                        .filter(v -> raw(d, v) && v.role() == SemanticType.TIME)
                        .isPresent();
    }

    static boolean stockCount(String name) {
        var words = IdentifierWords.of(name);
        return (words.tokens().size() == 2
                        && words.prefix(TERMS, "snapshot.stock_word")
                        && TERMS.is("snapshot.count", words.last()))
                || TERMS.is("snapshot.conventional", name);
    }

    private static final Pattern STOCK = snapshot("stock");
    private static final Pattern EXCLUDE = snapshot("excluded");
    private static final Pattern END = snapshot("end");

    /** 自然文字命中词组，物理标识符按下划线或空格分词。 */
    private static Pattern snapshot(String category) {
        String key = "snapshot." + category;
        return Pattern.compile(
                "(?iu)" + TERMS.rx(key) + "|(?:^|[_ ])" + TERMS.rx(key + "_word") + "(?:[_ ]|$)");
    }

    static boolean marked(String text) {
        return STOCK.matcher(text).find();
    }

    static boolean quantity(String name) {
        String label = FileMeasure.split(name).name();
        return marked(label)
                && !EXCLUDE.matcher(label).find()
                && label.matches("(?iu).*" + TERMS.rx("snapshot.quantity") + "$");
    }

    static String title(String label) {
        return END.matcher(label).find() ? label : "期末" + label;
    }

    static boolean supported(FieldSpec field, String header, String name, String unit) {
        var source = header.isBlank() ? field.column() : FileMeasure.split(header).name();
        if (!marked(source)
                || !marked(name)
                || EXCLUDE.matcher(source + " " + field.column() + " " + name).find()) {
            return false;
        }
        var scale = UnitEvidence.of(unit);
        if (scale == null
                || !scale.dimension().matches("计数|质量|体积|长度")
                || TERMS.is("snapshot.excluded_unit", unit)) {
            return false;
        }
        String counter = counter(name);
        return (counter.isEmpty() || unit.equals(counter)) && quantity(name);
    }

    static String counter(String name) {
        if (!name.endsWith("数") || name.length() < 2) {
            return "";
        }
        var counter = name.substring(name.length() - 2, name.length() - 1);
        return CountUnit.recognized(counter) ? counter : "";
    }

    static boolean ready(
            DatasetSpec d,
            TableMeta base,
            List<String> primary,
            @Nullable DataSourceRecord file,
            DataSourceService sources) {
        var time = d.timeField();
        if (time == null || time.isBlank()) {
            return false;
        }
        var date = d.field(time).orElse(null);
        if (date == null
                || date.role() != SemanticType.TIME
                || !raw(d, date)
                || !date.dataType().equalsIgnoreCase("DATE")
                || d.fields().stream()
                                .filter(f ->
                                        f.role() == SemanticType.TIME
                                                && f.alias().equals(d.base().alias()))
                                .count()
                        != 1
                || !d.segments().isEmpty()
                || d.base().customSql()) {
            return false;
        }
        if (file != null) {
            return fileReady(d, base, file, sources, date);
        }
        return primary.size() >= 2
                && primary.stream().anyMatch(k -> k.equalsIgnoreCase(date.column()))
                && GrainEvidence.bind(d, primary).size() == primary.size()
                && primary.stream()
                        .allMatch(k ->
                                base.columns().stream()
                                        .anyMatch(c ->
                                                c.name().equalsIgnoreCase(k)
                                                        && c.primaryKey()
                                                        && !ModelConcepts.sensitive(c)));
    }

    private static boolean raw(DatasetSpec d, FieldSpec f) {
        return !f.calculated()
                && f.alias().equals(d.base().alias())
                && !f.hidden()
                && f.sensitivity() == 0
                && !f.suspectedSensitive();
    }

    /** 文件只核对一列明确的对象编号和一列日期；只取汇总计数，不读取任何实际值。 */
    private static boolean fileReady(
            DatasetSpec d,
            TableMeta table,
            DataSourceRecord source,
            DataSourceService sources,
            FieldSpec date) {
        var ids =
                table.columns().stream()
                        .filter(c -> {
                            String label = Objects.toString(c.remarks(), "");
                            return FileGrain.identifier(label) || label.matches(".*(?:编码|代码)$");
                        })
                        .toList();
        if (ids.size() != 1
                || ModelConcepts.sensitive(ids.getFirst())
                || !"uploaded_data".equalsIgnoreCase(table.name())
                || !date.column().matches("(?i)field_[1-9][0-9]*")
                || !ids.getFirst().name().matches("(?i)field_[1-9][0-9]*")) {
            return false;
        }
        var id = ids.getFirst();
        var identity =
                d.fields().stream()
                        .filter(f ->
                                raw(d, f)
                                        && f.column().equalsIgnoreCase(id.name())
                                        && f.name().equals(id.remarks())
                                        && (f.role() == SemanticType.IDENTIFIER
                                                || f.role() == SemanticType.DIMENSION))
                        .toList();
        if (identity.size() != 1
                || table.columns().stream()
                        .noneMatch(c ->
                                c.name().equalsIgnoreCase(date.column())
                                        && c.dataType().equalsIgnoreCase("DATE")
                                        && !ModelConcepts.sensitive(c))) {
            return false;
        }
        return uniqueDay(source, sources, date, id);
    }

    private static boolean uniqueDay(
            DataSourceRecord source,
            DataSourceService sources,
            FieldSpec date,
            TableMeta.Column id) {
        String keys = date.column() + "," + id.name();
        String sql =
                "SELECT COUNT(*), MAX(n), COUNT("
                        + date.column()
                        + "), COUNT("
                        + id.name()
                        + ") FROM (SELECT "
                        + keys
                        + ", COUNT(*) AS n FROM uploaded_data GROUP BY "
                        + keys
                        + ") g";
        try {
            var values =
                    sources.select(source.tenant(), source.key(), sql, List.of(), Map.of(), 1)
                            .rows()
                            .getFirst();
            return values.get(0) instanceof Number rows
                    && rows.longValue() > 0
                    && values.get(1) instanceof Number max
                    && max.longValue() == 1
                    && rows.equals(values.get(2))
                    && rows.equals(values.get(3));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}

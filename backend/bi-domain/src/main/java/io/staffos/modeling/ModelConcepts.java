package io.staffos.modeling;

import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 只解释列名、注释和既有绑定。指标定义是待确认建议，不推断货币币种、过滤条件或去重口径。 */
final class ModelConcepts {

    private static final Vocabulary TERMS = Vocabulary.of("modeling");
    private static final Vocabulary DISPLAY = Vocabulary.of("modeling", "zh");

    /** 标识符先解析为语义码，再由产品显示词典命名。未知词素不能只翻译一部分。 */
    private static String businessName(FieldSpec field, String physical) {
        if (!field.name().equalsIgnoreCase(field.column())) {
            return field.name();
        }
        String key = IdentifierWords.of(physical).key();
        String direct = translated("column", key);
        if (!direct.isEmpty()) {
            return direct;
        }
        var parts = key.split("_");
        if (parts.length < 2 || parts.length > 5) {
            return field.name();
        }
        var translated = new StringBuilder();
        for (String part : parts) {
            String word = translated("part", part);
            if (word.isEmpty()) {
                return field.name();
            }
            translated.append(word);
        }
        return translated.toString();
    }

    private static String translated(String kind, String token) {
        String concept = TERMS.meaning(kind, token);
        String key = kind + "." + concept;
        return DISPLAY.has(key) ? DISPLAY.terms(key).getFirst() : "";
    }

    private ModelConcepts() {}

    static boolean sensitive(TableMeta.Column column) {
        return ColumnEvidence.sensitivity(column) >= 2;
    }

    /** 和现有草稿逐列比较。缺失与新增同时发生时只提示可能改名，不能擅自移植旧映射。 */
    static void drift(DatasetSpec spec, TableMeta table, List<String> messages) {
        var columns =
                table.columns().stream()
                        .collect(Collectors.toMap(c -> lower(c.name()), c -> c, (x, y) -> x));
        int lost = 0;
        int changed = 0;
        for (var field : spec.fields()) {
            if (!field.alias().equals(spec.base().alias()) || field.calculated()) {
                continue;
            }
            var c = columns.remove(lower(field.column()));
            if (c == null) {
                lost++;
            } else if (!field.dataType().equalsIgnoreCase(c.dataType())) {
                changed++;
            }
        }
        if (!columns.isEmpty() || lost > 0 || changed > 0) {
            messages.add(
                    "对照主表：未映射 "
                            + columns.size()
                            + " 列，缺失 "
                            + lost
                            + " 列，类型变化 "
                            + changed
                            + " 列。"
                            + (lost > 0 && !columns.isEmpty()
                                    ? "可能有列改名，请核对原映射。"
                                    : "保留原有字段定义，请复核。"));
        }
    }

    static List<AutoModeler.BusinessField> describe(
            DatasetSpec spec, TableMeta base, SemanticModel model, List<String> pk) {
        List<AutoModeler.BusinessField> result = new ArrayList<>();
        var columns =
                base.columns().stream()
                        .collect(Collectors.toMap(c -> lower(c.name()), c -> c, (a, b) -> a));
        for (FieldSpec f : spec.fields()) {
            if (!spec.base().alias().equals(f.alias()) || f.calculated()) {
                continue;
            }
            var c = columns.get(lower(f.column()));
            if (c == null) {
                continue;
            }
            boolean secret = protectedField(f, c);
            String name = secret ? "受保护字段" : businessName(f, c.name());
            boolean translate = !name.equals(f.name());
            String reason = c.remarks() != null ? "列注释" : translate ? "业务字段命名" : "字段与类型";
            if (f.dimension() != null && model.dimension(f.dimension()).isPresent()) {
                reason = "已绑定共享维度";
            }
            if (secret) {
                reason = "敏感字段不生成指标、不用于推断关联";
            }
            if (!secret && f.role() == SemanticType.MEASURE && ambiguous(f)) {
                reason = "非可加或去重口径待确认";
            }
            result.add(
                    new AutoModeler.BusinessField(
                            f.key(),
                            name,
                            f.role(),
                            secret ? null : f.dimension(),
                            reason,
                            secret,
                            translate && !secret,
                            c.dataType(),
                            c.nullable(),
                            pk.indexOf(c.name()) + 1));
        }
        return List.copyOf(result);
    }

    private static boolean protectedField(FieldSpec f, TableMeta.Column c) {
        return f.suspectedSensitive()
                || f.sensitivity() >= 2
                || sensitive(c)
                || FieldInference.fileSensitivity(f.name()) >= 2;
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    static TableKind kind(TableMeta table, List<AutoModeler.BusinessField> fields) {
        var name = lower(table.name());
        if (historical(name)) {
            return TableKind.HISTORY;
        }
        if (bridge(table)) {
            return TableKind.BRIDGE;
        }
        var tokens = IdentifierWords.of(table.name());
        if (tokens.any(TERMS, "snapshot.table")
                || fields.stream()
                        .anyMatch(f ->
                                TERMS.pattern("snapshot.label").matcher(f.name()).find()
                                        || StockSnapshot.quantity(f.name()))) {
            return TableKind.SNAPSHOT;
        }
        boolean measured =
                fields.stream()
                        .anyMatch(f -> f.role() == SemanticType.MEASURE && !f.protectedField());
        boolean timed =
                fields.stream().anyMatch(f -> f.role() == SemanticType.TIME && !f.protectedField());
        // 同时存在业务日期和度量时，不能只按表名前缀把事实判为维表。
        if (dictionary(table.remarks())
                || tokens.prefix(TERMS, "table.dimension") && !(measured && timed)) {
            return TableKind.REFERENCE;
        }
        if (measured) {
            return tokens.any(TERMS, "table.summary_word") || FieldNames.summary(table.remarks())
                    ? TableKind.SUMMARY
                    : TableKind.DETAIL;
        }
        return TableKind.UNKNOWN;
    }

    private static boolean dictionary(@Nullable String remarks) {
        return remarks != null
                && TERMS.terms("table.dictionary").stream().anyMatch(remarks.strip()::endsWith);
    }

    static boolean historical(String table) {
        return IdentifierWords.of(table).tokens().stream()
                .anyMatch(word -> TERMS.is("table.history", word) || word.matches("scd[0-9]?"));
    }

    static boolean bridge(TableMeta t) {
        String name = lower(t.name());
        return List.of(name.split("_")).stream().anyMatch(w -> TERMS.is("table.bridge", w))
                || t.columns().size() >= 2
                        && t.columns().stream()
                                .allMatch(c ->
                                        lower(c.name()).matches(".+_" + TERMS.rx("key.column")));
    }

    /** 表名只是弱证据。资料表有清晰主键和纯描述属性时，允许进一步核对真实的声明外键。 */
    static boolean referenceShape(TableMeta table) {
        var text = java.util.Objects.toString(table.remarks(), "").strip();
        if (!text.matches(".+" + TERMS.rx("table.reference") + TERMS.rx("table.entity") + "?$")
                || TERMS.pattern("table.exclude").matcher(text).find()
                || table.columns().stream().noneMatch(TableMeta.Column::primaryKey)) {
            return false;
        }
        var attributes = table.columns().stream().filter(c -> !c.primaryKey()).toList();
        return !attributes.isEmpty()
                && attributes.stream()
                        .allMatch(c ->
                                !sensitive(c)
                                        && !lower(c.name())
                                                .matches(".*_" + TERMS.rx("key.reference"))
                                        && lower(c.dataType()).matches(".*(?:char|text|string).*")
                                        && !ColumnComment.of(c.remarks()).name().isBlank());
    }

    static String grain(List<AutoModeler.BusinessField> fields, List<String> pk) {
        if (!pk.isEmpty()) {
            List<String> labels = new ArrayList<>();
            for (String key : pk) {
                var f =
                        fields.stream()
                                .filter(x -> x.key().equalsIgnoreCase(key) && !x.protectedField())
                                .findFirst();
                if (f.isEmpty()) {
                    return "";
                }
                labels.add(f.get().name());
            }
            return String.join(" × ", labels);
        }
        var labels =
                fields.stream()
                        .filter(f -> !f.protectedField() && f.role() != SemanticType.MEASURE)
                        .map(AutoModeler.BusinessField::name)
                        .distinct()
                        .toList();
        return labels.isEmpty() || labels.size() > 6 ? "" : String.join(" × ", labels);
    }

    private static boolean ambiguous(FieldSpec f) {
        // 英文按整词判断，避免 duration 被当成 ratio。
        return List.of(lower(f.column()).split("_")).stream()
                        .anyMatch(w -> TERMS.is("table.ambiguous", w))
                || lower(f.column()).contains("unit_cost")
                || TERMS.pattern("label.ambiguous").matcher(f.name()).find();
    }

    static FieldSpec rename(FieldSpec f, String name) {
        return new FieldSpec(
                f.key(),
                f.alias(),
                f.column(),
                f.dataType(),
                f.role(),
                name,
                f.description(),
                f.sensitivity(),
                f.hidden(),
                f.dimension(),
                f.suspectedSensitive(),
                f.calc());
    }
}

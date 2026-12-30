package io.staffos.modeling;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** 字段级的来源声明。列键必须和当前来源版本的同步列同时匹配，不从任意说明抽取键值。 */
record SourceDictionary(String name, String unit, String basis, String object, String counter) {
    /** 版本化来源声明的固定协议键，不通过问数词义扩展授权。 */
    private enum Key {
        SOURCE("来源"),
        VERSION("版本"),
        COLUMN("列"),
        NAME("名称"),
        UNIT("单位"),
        SCALE("倍率"),
        PRICE_BASIS("计价基准"),
        OBJECT("记录对象"),
        COUNTER("计数单位");
        private final String field;

        Key(String field) {
            this.field = field;
        }

        static Key parse(String field) {
            for (var key : values()) {
                if (key.field.equals(field)) {
                    return key;
                }
            }
            throw new IllegalArgumentException("来源字典存在重复、未知或空白项。");
        }
    }

    private static final Pattern VALUE = Pattern.compile("[\\p{IsHan}A-Za-z0-9_%.％‰㎡³-]{1,64}");
    private static final Pattern CODE = Pattern.compile("(?i)[a-z][a-z0-9_]{0,23}");

    static boolean present(FieldSpec field) {
        return field.description().strip().matches("(?s)^字典\\s*[:：].*");
    }

    /** 字典中的来源和物理定位只留在管理端，问数仅能读取已采纳的业务名称和单位。 */
    static String publishedDescription(DatasetSpec draft, FieldSpec field) {
        if (!present(field)) {
            return field.description().isBlank()
                    ? field.name()
                    : field.name() + "：" + field.description();
        }
        boolean approved =
                draft.metrics().stream()
                        .filter(m -> Objects.toString(m.fileEvidence(), "").startsWith("v2:"))
                        .map(DatasetSpec.MetricSpec::aggregation)
                        .filter(Objects::nonNull)
                        .anyMatch(a -> a.field().equals(field.key()));
        if (!approved) {
            return field.name();
        }
        var declaration = entries(field.description());
        if (!declaration.containsKey(Key.NAME)) {
            return field.name();
        }
        var denominator = declaration.get(Key.PRICE_BASIS);
        return field.name()
                + "："
                + declaration.get(Key.NAME)
                + "（"
                + declaration.get(Key.UNIT)
                + (denominator == null ? "" : "/" + denominator)
                + "）";
    }

    static SourceDictionary read(DataSourceRecord source, FieldSpec field) {
        var entries = entries(field.description());
        if (!source.key().equals(entries.get(Key.SOURCE))
                || !Long.toString(source.version()).equals(entries.get(Key.VERSION))
                || !field.key().equals(entries.get(Key.COLUMN))
                || !field.key().equalsIgnoreCase(field.column())) {
            throw new IllegalArgumentException("来源、版本或列键不匹配，请重新核对本批字典。");
        }
        if (field.hidden()
                || field.calculated()
                || field.suspectedSensitive()
                || field.sensitivity() >= 2) {
            throw new IllegalArgumentException("该列不能接收字典声明。");
        }
        if (entries.containsKey(Key.OBJECT) || entries.containsKey(Key.COUNTER)) {
            return row(entries, field);
        }
        return measure(entries, field);
    }

    private static Map<Key, String> entries(String description) {
        String note = description.strip();
        if (note.length() > 400 || !note.matches("字典\\s*[:：].+")) {
            throw new IllegalArgumentException("请按来源字典格式填写一行完整声明。");
        }
        var values = new EnumMap<Key, String>(Key.class);
        for (String part : note.replaceFirst("^字典\\s*[:：]", "").split("[;；]", -1)) {
            String[] pair = part.split("=", -1);
            if (pair.length != 2
                    || !VALUE.matcher(pair[1].strip()).matches()
                    || values.put(Key.parse(pair[0].strip()), pair[1].strip()) != null) {
                throw new IllegalArgumentException("来源字典存在重复、未知或空白项。");
            }
        }
        return values;
    }

    private static SourceDictionary row(Map<Key, String> entries, FieldSpec field) {
        String object = entries.getOrDefault(Key.OBJECT, "");
        String counter = entries.getOrDefault(Key.COUNTER, "");
        if (entries.size() != 5
                || !object.matches("[\\p{IsHan}]{2,20}")
                || FieldInference.fileSensitivity(object) >= 2
                || !FileGrain.identifier(field.name())
                || field.role() != SemanticType.DIMENSION && field.role() != SemanticType.IDENTIFIER
                || !FileMeasure.validCounter(counter)) {
            throw new IllegalArgumentException("记录对象和计数单位须同时声明，只用于可核实的记录编号。");
        }
        return new SourceDictionary("", "", "", object, counter);
    }

    private static SourceDictionary measure(Map<Key, String> entries, FieldSpec field) {
        String title = entries.getOrDefault(Key.NAME, "");
        String unit = UnitEvidence.canonicalCurrency(entries.getOrDefault(Key.UNIT, ""));
        String basis = entries.getOrDefault(Key.PRICE_BASIS, "");
        if (field.role() != SemanticType.MEASURE
                || !title.matches("[\\p{IsHan}A-Za-z0-9]{2,24}")
                || FieldInference.fileSensitivity(title) >= 2
                || FileGrain.identifier(title)) {
            throw new IllegalArgumentException("请为数值字段填写非敏感的业务名称。");
        }
        var proof = UnitEvidence.of(unit);
        if (proof == null || !proof.matches(entries.getOrDefault(Key.SCALE, ""))) {
            throw new IllegalArgumentException("字典单位未知或倍率与单位不一致，请核对原始单位。");
        }
        if (!basis.isEmpty()
                && (!"金额".equals(proof.dimension()) || UnitEvidence.of(basis) == null)) {
            throw new IllegalArgumentException("请核对价格的币种和计价基准。");
        }
        return new SourceDictionary(title, unit, basis, "", "");
    }

    FileMeasure resolve(FieldSpec field, String header) {
        String original = basis.isEmpty() ? header : PriceBasis.withoutBasis(header);
        String title = basis.isEmpty() ? field.name() : PriceBasis.withoutBasis(field.name());
        var existing = FileMeasure.read(title, original, "");
        var raw = FileMeasure.split(original);
        if (existing == null
                || !UnitClaims.agree(unit, header, field.name())
                || !existing.unit().isEmpty() && !UnitEvidence.same(unit, existing.unit())) {
            throw new IllegalArgumentException("字典与表头或字段名的单位、倍率存在冲突。");
        }
        if (!compatibleName(raw.name()) || !compatibleName(existing.name())) {
            throw new IllegalArgumentException("字典名称与已有业务名称不一致，不能用字典覆盖原有口径。");
        }
        return new FileMeasure(name, unit);
    }

    private boolean compatibleName(String original) {
        return name.equals(original)
                || CODE.matcher(original).matches()
                        && !original.toLowerCase(java.util.Locale.ROOT)
                                .matches(
                                        ".*(?:^|_)"
                                                + Vocabulary.of("measures")
                                                        .rx("dictionary.forbidden")
                                                + "(?:_|$).*");
    }
}

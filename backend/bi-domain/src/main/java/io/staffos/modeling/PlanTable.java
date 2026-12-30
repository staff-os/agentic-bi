package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.TableRef;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** 仅依赖同步目录的表分类。字段角色和敏感范围先于候选解释及探测确定。 */
record PlanTable(
        TableMeta table,
        DatasetSpec spec,
        String role,
        boolean safe,
        boolean ambiguous,
        boolean protectedKey,
        List<String> primary) {
    private static final Vocabulary LEXICON = Vocabulary.of("dialogue");

    static PlanTable inspect(
            Scope scope,
            SemanticModel model,
            DataSourceRecord source,
            String domain,
            TableMeta table,
            boolean ambiguous) {
        String name = java.util.Objects.toString(table.remarks(), "").strip();
        if (name.isBlank()
                || name.length() > 64
                || name.chars().anyMatch(Character::isISOControl)
                || FieldInference.fileSensitivity(name) >= 2) {
            name = table.name().substring(0, Math.min(table.name().length(), 64));
        }
        String stem = table.name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        String key =
                "ds_"
                        + stem.substring(0, Math.min(stem.length(), 19))
                        + "_"
                        + Hashing.shortSha256(
                                List.of(scope.tenant(), source.key(), domain, table.qualifiedName())
                                        .toString());
        // 不按跨表同名字段绑定维度。每份新草稿拥有独立、确定的语义标识。
        var inferred =
                FieldInference.infer(
                        source.type() == io.staffos.datasource.DataSourceType.FILE
                                ? table
                                : BusinessGloss.labeled(table),
                        source.type(),
                        "f",
                        Set.of(),
                        Set.of(),
                        SemanticModel.builder().build(),
                        List.of(),
                        key);
        var fields = new ArrayList<FieldSpec>();
        var known =
                model.table(source.key(), table.name())
                        .map(PhysicalTable::columns)
                        .orElse(List.of());
        for (var field : inferred.fields()) {
            int level =
                    known.stream()
                            .filter(c -> c.name().equalsIgnoreCase(field.column()))
                            .mapToInt(PhysicalTable.Column::sensitivity)
                            .max()
                            .orElse(0);
            boolean secret =
                    field.suspectedSensitive()
                            || field.sensitivity() >= 2
                            || level >= 2
                            || table.columns().stream()
                                    .anyMatch(c ->
                                            c.name().equalsIgnoreCase(field.column())
                                                    && ModelConcepts.sensitive(c));
            if (secret || Math.max(level, field.sensitivity()) > scope.clearance()) {
                // 保留隐藏列的密级，避免底层物理目录误登记为公开列。
                fields.add(
                        new FieldSpec(
                                field.key(),
                                field.alias(),
                                field.column(),
                                field.dataType(),
                                SemanticType.IDENTIFIER,
                                "受保护字段",
                                "",
                                Math.max(2, Math.max(level, field.sensitivity())),
                                true,
                                null,
                                true,
                                null));
            } else if (level > field.sensitivity()) {
                fields.add(
                        new FieldSpec(
                                field.key(),
                                field.alias(),
                                field.column(),
                                field.dataType(),
                                field.role(),
                                field.name(),
                                field.description(),
                                level,
                                field.hidden(),
                                field.dimension(),
                                false,
                                null));
            } else {
                fields.add(field);
            }
        }
        var dimensions = usedDimensions(inferred.dimensions(), fields);
        var dates =
                fields.stream().filter(f -> f.role() == SemanticType.TIME && !f.hidden()).toList();
        String date = dates.size() == 1 ? dates.getFirst().key() : null;
        var spec =
                new DatasetSpec(
                        key,
                        name,
                        "多表建模候选，发布前请核对粒度、时间和口径。",
                        domain,
                        source.key(),
                        "",
                        "",
                        new TableRef(table.name(), "f"),
                        List.of(),
                        date,
                        fields,
                        dimensions,
                        List.of(),
                        List.of(),
                        List.of());
        var keys =
                table.columns().stream()
                        .filter(TableMeta.Column::primaryKey)
                        .map(TableMeta.Column::name)
                        .toList();
        boolean protectedKey =
                keys.stream()
                        .anyMatch(k ->
                                fields.stream()
                                        .noneMatch(f ->
                                                f.column().equalsIgnoreCase(k)
                                                        && f.sensitivity() < 2
                                                        && !f.suspectedSensitive()));
        boolean safe =
                SpecValidator.safeTable(table.name(), source.type())
                        && table.type().equals("TABLE");
        return new PlanTable(
                table, spec, role(table, spec, keys), safe, ambiguous, protectedKey, keys);
    }

    private static String role(TableMeta table, DatasetSpec spec, List<String> keys) {
        String text = String.valueOf(table.remarks());
        if (RelationFinder.temporal(table)) {
            return "HISTORY";
        }
        if (ModelConcepts.bridge(table)) {
            return ModelConcepts.referenceShape(table) ? "DIMENSION" : "BRIDGE";
        }
        if (RelationFinder.RELATIONS.terms("table.bridge").stream()
                .anyMatch(text.strip()::endsWith)) {
            return "BRIDGE";
        }
        var fields = ModelConcepts.describe(spec, table, SemanticModel.builder().build(), keys);
        var kind = ModelConcepts.kind(table, fields);
        boolean quantities =
                fields.stream()
                        .anyMatch(f -> !f.protectedField() && f.role() == SemanticType.MEASURE);
        boolean temporal =
                fields.stream().anyMatch(f -> !f.protectedField() && f.role() == SemanticType.TIME);
        if (unsubstantiated(quantities, keys, table, spec)) {
            return "UNKNOWN";
        }
        return classify(kind, text, temporal, quantities, fields, spec, keys);
    }

    private static boolean unsubstantiated(
            boolean quantities, List<String> keys, TableMeta table, DatasetSpec spec) {
        return quantities && keys.isEmpty() && !describedMeasure(table, spec);
    }

    private static String classify(
            TableKind kind,
            String text,
            boolean temporal,
            boolean quantities,
            List<AutoModeler.BusinessField> fields,
            DatasetSpec spec,
            List<String> keys) {
        if (kind == TableKind.SNAPSHOT || ModelEvidence.snapshot(spec, fields)) {
            return "SNAPSHOT";
        }
        if (kind == TableKind.REFERENCE || FieldNames.master(text)) {
            return temporal && quantities ? "UNKNOWN" : "DIMENSION";
        }
        if (quantities && temporal) {
            return "FACT";
        }
        boolean attributes =
                fields.stream()
                        .anyMatch(f -> !f.protectedField() && f.role() == SemanticType.DIMENSION);
        if (!temporal && !quantities && !keys.isEmpty() && attributes) {
            return "DIMENSION";
        }
        return "UNKNOWN";
    }

    /** 类型组合只证明物理结构。没有键时至少要有可解释的度量名或来源说明。 */
    private static boolean describedMeasure(TableMeta table, DatasetSpec draft) {
        return draft.fields().stream()
                .filter(f ->
                        f.role() == SemanticType.MEASURE && !f.hidden() && !f.suspectedSensitive())
                .anyMatch(f -> meaningful(f.column()) || meaningful(UnitClaims.header(table, f)));
    }

    private static boolean meaningful(String label) {
        var name = ColumnComment.measure(label).name().strip();
        if (name.isBlank()
                || name.matches(
                        LEXICON.expand("(?i)(?:col(?:umn)?|{{field.placeholder}})[_ ]*[0-9]*"))) {
            return false;
        }
        return name.matches(".*[\\p{IsHan}]{2,}.*") || name.matches(".*[A-Za-z]{3,}.*");
    }

    boolean versioned() {
        return versioned(table.name());
    }

    static boolean versioned(String table) {
        var words = IdentifierWords.of(table);
        return words.tokens().stream().anyMatch(RelationFinder::version)
                || words.any(RelationFinder.RELATIONS, "table.backup")
                || words.key()
                        .matches(
                                "(?:.*_)?(?:part[0-9]+|p?[12][0-9]{3}(?:_?[01][0-9](?:_?[0-3][0-9])?)?)(?:_.*)?");
    }

    boolean lookup() {
        return role.equals("DIMENSION")
                && safe
                && !versioned()
                && !ambiguous
                && !protectedKey
                && !primary.isEmpty();
    }

    String status() {
        if (ambiguous || !safe || role.equals("HISTORY") || role.equals("BRIDGE")) {
            return "BLOCKED";
        }
        if (role.equals("DIMENSION")) {
            return "REFERENCE";
        }
        if (role.equals("UNKNOWN")
                || protectedKey
                || spec.timeField() == null
                || spec.fields().stream()
                        .noneMatch(f -> f.role() == SemanticType.MEASURE && !f.hidden())) {
            return "REVIEW";
        }
        return "READY";
    }

    /** 联入后按关联表实际列再查一次目录密级，不能仅依靠新别名推断。 */
    private static boolean allowedLookupField(
            List<PlanTable> tables, DatasetSpec draft, FieldSpec f) {
        var target = draft.tableOf(f.alias()).orElseThrow();
        var matches =
                tables.stream()
                        .filter(t -> t.lookup() && t.table().name().equals(target))
                        .flatMap(t -> t.spec().fields().stream())
                        .filter(original -> original.column().equalsIgnoreCase(f.column()))
                        .toList();
        if (matches.size() != 1) {
            return false;
        }
        var original = matches.getFirst();
        return !original.hidden()
                && !original.suspectedSensitive()
                && original.dataType().equalsIgnoreCase(f.dataType())
                && original.sensitivity() <= f.sensitivity();
    }

    private static List<DimensionSpec> usedDimensions(
            List<DimensionSpec> dimensions, List<FieldSpec> fields) {
        var used = fields.stream().map(FieldSpec::dimension).collect(Collectors.toSet());
        return dimensions.stream().filter(d -> used.contains(d.key())).toList();
    }

    /** 两份草稿同时采用时，重名维度不共用定义，超长名称按完整键派生稳定后缀。 */
    static DatasetSpec namespace(DatasetSpec draft, List<PlanTable> tables) {
        var dims = new ArrayList<DimensionSpec>();
        var fields = new ArrayList<FieldSpec>();
        for (var f : draft.fields()) {
            if (!f.alias().equals(draft.base().alias()) && !allowedLookupField(tables, draft, f)) {
                continue;
            }
            if (f.dimension() == null) {
                fields.add(f);
                continue;
            }
            var d = draft.dimension(f.dimension()).orElseThrow();
            String full = draft.key() + "_" + d.key();
            String key =
                    full.length() <= 63
                            ? full
                            : full.substring(0, 45) + "_" + Hashing.shortSha256(full);
            dims.add(new DimensionSpec(key, d.name(), d.synonyms(), d.type(), null, d.values()));
            fields.add(
                    new FieldSpec(
                            f.key(),
                            f.alias(),
                            f.column(),
                            f.dataType(),
                            f.role(),
                            f.name(),
                            f.description(),
                            f.sensitivity(),
                            f.hidden(),
                            key,
                            f.suspectedSensitive(),
                            f.calc()));
        }
        return draft.withModel(draft.joins(), fields, dims);
    }
}

package io.staffos.modeling;

import io.staffos.modeling.DatabasePlanner.Catalog;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 仅从已通过规则和权限校验的草稿提取语义对象。物理绑定和业务键仅供本地核对。 */
record SemanticSubject(
        String dataset,
        String key,
        String name,
        String unit,
        Kind kind,
        Origin origin,
        String label,
        String words) {
    enum Kind {
        MEASURE("指标"),
        DIMENSION("维度");
        final String title;

        Kind(String title) {
            this.title = title;
        }
    }

    record Origin(String table, String column, Kind kind, String unit) {}

    record Input(int id, Kind kind, String label, String words, String unit) {}

    Input input(int id) {
        return new Input(id, kind, label, words, unit);
    }

    static List<SemanticSubject> collect(Catalog catalog, DatasetSpec draft) {
        List<SemanticSubject> result = new ArrayList<>();
        for (var m : draft.metrics()) {
            var agg = m.aggregation();
            if (agg == null
                    || agg.function() != AggFunction.SUM
                    || m.additivity() != Additivity.ADDITIVE
                    || !m.filters().isEmpty()
                    || m.ratio()
                    || m.synonyms().size() >= 6
                    || !m.unit().isEmpty() && UnitEvidence.of(m.unit()) == null) {
                continue;
            }
            var f = draft.field(agg.field()).orElse(null);
            if (f != null
                    && f.role() == SemanticType.MEASURE
                    && f.alias().equals(draft.base().alias())) {
                add(catalog, draft, f, m.key(), m.name(), m.unit(), Kind.MEASURE, result);
            }
        }
        for (var d : draft.dimensions()) {
            if (d.synonyms().size() >= 6 || catalog.model().dimension(d.key()).isPresent()) {
                continue;
            }
            var fields =
                    draft.fields().stream().filter(f -> d.key().equals(f.dimension())).toList();
            if (fields.size() == 1 && fields.getFirst().role() == SemanticType.DIMENSION) {
                add(
                        catalog,
                        draft,
                        fields.getFirst(),
                        d.key(),
                        d.name(),
                        "",
                        Kind.DIMENSION,
                        result);
            }
        }
        // 相同显示名称不能作为确认回放时的唯一证据。
        return result.stream()
                .filter(s ->
                        result.stream()
                                        .filter(t ->
                                                t.kind() == s.kind() && t.name().equals(s.name()))
                                        .count()
                                == 1)
                .toList();
    }

    private static void add(
            Catalog catalog,
            DatasetSpec draft,
            FieldSpec f,
            String key,
            String name,
            String unit,
            Kind kind,
            List<SemanticSubject> result) {
        var origin = origin(catalog, draft, f, kind, unit);
        if (origin == null) {
            return;
        }
        // 只传短标签和标识符词素，不传原始备注、枚举、行数据、表名、域、目标或查询。
        var words = String.join(" ", IdentifierWords.of(f.column()).tokens());
        var label = name.equalsIgnoreCase(f.column()) ? words : name;
        if (!AliasPolicy.safe(label) || !safeText(f.column()) || !safeText(name)) {
            return;
        }
        if (!AliasPolicy.safe(words)) {
            words = "";
        }
        result.add(new SemanticSubject(draft.key(), key, name, unit, kind, origin, label, words));
    }

    private static boolean safeText(String value) {
        return value.length() <= 64
                && FieldInference.fileSensitivity(value) == 0
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static @Nullable Origin origin(
            Catalog catalog, DatasetSpec draft, FieldSpec f, Kind kind, String unit) {
        if (f.sensitivity() != 0 || f.hidden() || f.calculated() || f.suspectedSensitive()) {
            return null;
        }
        String table = draft.tableOf(f.alias()).orElse("");
        var available =
                catalog.tables().stream().filter(t -> t.table().name().equals(table)).toList();
        if (available.size() != 1
                || available.getFirst().ambiguous()
                || available.getFirst().versioned()) {
            return null;
        }
        var source = available.getFirst();
        // 关联后生成的字段仍受原表已登记密级约束，不能只信当前投影的显示属性。
        if (source.spec().fields().stream()
                .noneMatch(original ->
                        original.column().equalsIgnoreCase(f.column())
                                && original.sensitivity() == 0
                                && !original.hidden()
                                && !original.suspectedSensitive())) {
            return null;
        }
        var columns =
                source.table().columns().stream()
                        .filter(c -> c.name().equalsIgnoreCase(f.column()))
                        .toList();
        if (columns.size() != 1) {
            return null;
        }
        var c = columns.getFirst();
        if (c.primaryKey()
                || ModelConcepts.sensitive(c)
                || !safeText(c.name())
                || FieldInference.fileSensitivity(Objects.toString(c.remarks(), "")) != 0) {
            return null;
        }
        return new Origin(source.table().qualifiedName(), c.name(), kind, unit);
    }

    /** 反查后再次核对名称、物理词素与译名的属性角色。未知角色不提供额外证据。 */
    boolean consistent(String alias) {
        if (kind != Kind.DIMENSION) {
            return true;
        }
        return java.util.stream.Stream.of(label, words, alias)
                        .map(SemanticSubject::attribute)
                        .filter(role -> !role.isEmpty())
                        .distinct()
                        .limit(2)
                        .count()
                <= 1;
    }

    private static final io.staffos.language.Vocabulary TERMS =
            io.staffos.language.Vocabulary.of("modeling");
    private static final java.util.regex.Pattern ATTRIBUTE =
            java.util.regex.Pattern.compile(
                    io.staffos.language.Vocabulary.boundary(TERMS.rxGroup("attribute")) + "$");

    private static String attribute(String label) {
        var m = ATTRIBUTE.matcher(io.staffos.language.Vocabulary.normalize(label));
        return m.find() ? TERMS.meaning("attribute", m.group()) : "";
    }

    boolean accepts(String alias) {
        return safeText(alias)
                && AliasPolicy.safe(alias)
                && !UnitEvidence.conflicts(alias, unit)
                && UnitClaims.agree(unit, alias)
                && MetricIdeas.compatibleLabel(alias, unit, kind == Kind.DIMENSION)
                && !MetricAliases.normalized(name).equals(MetricAliases.normalized(alias));
    }

    DatabasePlanner.ProposedTerm term(String alias) {
        return new DatabasePlanner.ProposedTerm(
                kind.title,
                name,
                alias,
                "模型建议 · 同列反查通过 · " + kind.title + (unit.isEmpty() ? "" : " · " + unit) + " · 待确认");
    }
}

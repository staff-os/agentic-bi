package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * 仅说明一行如何识别。数据库按主键顺序，文件仅证明本批次非空且唯一。
 * 摘要只用于发现变化，发布时仍从真实来源重新核对整组身份，不能信任客户端回传的摘要。
 */
public record GrainEvidence(
        List<String> fields,
        String kind,
        boolean batchOnly,
        long sourceVersion,
        String fingerprint) {
    public GrainEvidence {
        fields = fields == null ? List.of() : List.copyOf(fields);
    }

    /** 按物理列绑定，拒绝缺列、重复映射和被改成度量的键。 */
    static List<String> bind(DatasetSpec spec, List<String> primary) {
        List<String> ordered = new ArrayList<>();
        for (String column : primary) {
            var matches =
                    spec.fields().stream()
                            .filter(f ->
                                    !f.calculated()
                                            && f.alias().equals(spec.base().alias())
                                            && f.column().equalsIgnoreCase(column))
                            .toList();
            if (matches.size() != 1
                    || matches.getFirst().role() == SemanticType.MEASURE
                    || ordered.contains(matches.getFirst().key())) {
                return List.of();
            }
            ordered.add(matches.getFirst().key());
        }
        return List.copyOf(ordered);
    }

    static @Nullable GrainEvidence capture(
            DataSourceRecord source,
            TableMeta base,
            DatasetSpec spec,
            List<String> primary,
            String kind) {
        var fields = bind(spec, primary);
        var sync = source.lastSync();
        if (fields.isEmpty()
                || fields.size() > 16
                || !spec.segments().isEmpty()
                || spec.grain().isBlank()
                || spec.base().customSql()
                || sync != null && sync.truncated()) {
            return null;
        }
        var bindings = new ArrayList<String>();
        for (var key : fields) {
            FieldSpec f = spec.field(key).orElseThrow();
            if (source.type() == DataSourceType.FILE && !FileGrain.recordIdentity(spec, f.name())
                    || f.suspectedSensitive()
                    || f.sensitivity() >= 2
                    || base.columns().stream()
                            .noneMatch(c ->
                                    c.name().equalsIgnoreCase(f.column())
                                            && !ModelConcepts.sensitive(c)
                                            && c.dataType().equalsIgnoreCase(f.dataType()))) {
                return null;
            }
            bindings.add(
                    List.of(f.key(), f.column(), f.dataType(), f.role(), f.sensitivity())
                            .toString());
        }
        String stamp =
                Hashing.sha256(
                        List.of(
                                        source.tenant(),
                                        source.key(),
                                        source.type(),
                                        source.createdAt(),
                                        source.version(),
                                        Objects.toString(source.lastSync(), ""),
                                        base,
                                        spec.key(),
                                        spec.domain(),
                                        spec.grain(),
                                        spec.base().table(),
                                        spec.base().alias(),
                                        bindings,
                                        kind)
                                .toString());
        return new GrainEvidence(
                fields, kind, source.type() == DataSourceType.FILE, source.version(), stamp);
    }

    /** 只用当前目录和已发布配置核对适用范围，不访问业务库。 */
    boolean current(DataSourceRecord source, TableMeta base, DatasetSpec spec) {
        var columns =
                fields.stream()
                        .flatMap(k -> spec.field(k).stream())
                        .map(FieldSpec::column)
                        .toList();
        return kind != null && equals(capture(source, base, spec, columns, kind));
    }

    /** 只读路径先核对当前的完整主键覆盖。原始键序仍须在发布时取得真实声明。 */
    boolean coversIdentity(DataSourceRecord source, TableMeta base, DatasetSpec spec) {
        if (batchOnly
                || !source.key().equals(spec.dataSource())
                || !base.name().equals(spec.base().table())
                || !current(source, base, spec)) {
            return false;
        }
        var columns =
                fields.stream()
                        .flatMap(k -> spec.field(k).stream())
                        .map(FieldSpec::column)
                        .toList();
        return columns.size() == fields.size() && RelationStamp.complete(base, columns);
    }

    /** 发布时独立重新取得主键或复查本批次的非空唯一性。 */
    boolean recheck(
            String tenant,
            DataSourceService sources,
            DataSourceRecord source,
            TableMeta base,
            DatasetSpec spec,
            SemanticModel model) {
        if (!current(source, base, spec)) {
            return false;
        }
        var description = ModelConcepts.describe(spec, base, model, List.of());
        var role =
                batchOnly && ModelEvidence.snapshot(spec, description)
                        ? TableKind.SNAPSHOT
                        : ModelConcepts.kind(base, description);
        if (!role.label().equals(kind)) {
            return false;
        }
        List<String> primary;
        if (batchOnly) {
            primary = FileGrain.check(0, spec, sources, source, base, role, new ArrayList<>());
        } else {
            var keys = sources.keys(tenant, source.key(), base);
            if (!keys.current()) {
                return false;
            }
            primary = keys.primary();
        }
        return equals(capture(source, base, spec, primary, kind));
    }
}

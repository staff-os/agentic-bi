package io.staffos.modeling;

import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** 已发布模型的行标识依据。只有旧的代码管理模型保留原有人工确认建议。 */
public record GrainReview(boolean codeManaged, @Nullable GrainEvidence evidence) {

    /** 供对象建议调用，只读已同步的目录和发布快照，绝不重扫业务行。 */
    static GrainReview resolve(
            Scope scope,
            Dataset dataset,
            Optional<DatasetRecord> record,
            DataSourceService dataSources) {
        if (record.isEmpty()) {
            return new GrainReview(true, null);
        }
        var spec = record.get().published();
        var unknown = new GrainReview(false, null);
        if (spec == null
                || spec.grainEvidence() == null
                || !spec.dataSource().equals(dataset.dataSource())
                || !spec.base().table().equals(dataset.baseTable())
                || !spec.grain().equals(dataset.grain())) {
            return unknown;
        }
        var proof = spec.grainEvidence();
        var source = dataSources.get(scope.tenant(), spec.dataSource());
        var base = evidenceBase(spec, dataSources.tables(scope.tenant(), source.key()));
        if (base == null || !proof.current(source, base, spec)) {
            return unknown;
        }
        for (String k : proof.fields()) {
            var original = spec.field(k).orElseThrow();
            var field = dataset.field(k).orElse(null);
            if (original.hidden()
                    || field == null
                    || field.calculated()
                    || !field.expr().equals(original.alias() + "." + original.column())
                    || field.semanticType() != original.role()
                    || field.sensitivity() > scope.clearance()) {
                return unknown;
            }
        }
        return new GrainReview(false, proof);
    }

    private static @Nullable TableMeta evidenceBase(DatasetSpec spec, List<TableMeta> tables) {
        var matches =
                tables.stream()
                        .filter(t -> t.name().equalsIgnoreCase(spec.base().table()))
                        .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    /** 过期依据只会撤销自动建议，不阻止独立合法的手工口径发布。 */
    static DatasetSpec publication(
            String tenant,
            DataSourceRecord source,
            List<TableMeta> tables,
            DatasetSpec draft,
            ModelingService.Validation validation,
            DataSourceService dataSources,
            SemanticModel model) {
        var proof = draft.grainEvidence();
        if (proof == null) {
            return draft;
        }
        var base = evidenceBase(draft, tables);
        if (base != null && proof.recheck(tenant, dataSources, source, base, draft, model)) {
            return draft;
        }
        validation.issues().add(Issue.warning("dataset", "行身份依据已过期或不完整，不再用于对象建议。请重新核实粒度。"));
        return draft.withGrainEvidence(null);
    }
}

package io.staffos.semantic.model;

import io.staffos.common.Copies;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 业务定义，仅绑定语义字段和已发布资产的版本，不包含业务实例或计算表达式。 */
public record OntologyAsset(
        String id,
        long revision,
        Kind kind,
        String key,
        String label,
        String domain,
        String stewardRef,
        @Nullable String dataset,
        List<String> identityFields,
        @Nullable String grain,
        List<Property> properties,
        @Nullable String occurredAt,
        List<Ref> subjects,
        List<String> metricRefs,
        @Nullable OntologyRelation relation,
        @Nullable BusinessProfile profile) {
    /** 命名空间指业务编码体系，而非显示名称。状态约束只描述合法迁移，不推断缺失状态。 */
    public record BusinessProfile(
            String namespace,
            String timeRole,
            String calendar,
            String zone,
            @Nullable String currency,
            @Nullable String stateProperty,
            List<String> allowedCodes,
            List<String> terminalCodes,
            List<String> transitions) {
        public BusinessProfile {
            allowedCodes = Copies.list(allowedCodes);
            terminalCodes = Copies.list(terminalCodes);
            transitions = Copies.list(transitions);
        }
    }

    public OntologyAsset {
        identityFields = Copies.list(identityFields);
        properties = Copies.list(properties);
        subjects = Copies.list(subjects);
        metricRefs = Copies.list(metricRefs);
    }

    public enum Kind {
        OBJECT,
        EVENT,
        RELATION
    }

    public enum Mode {
        STATIC,
        VERSION_KEY,
        AT_EVENT,
        AS_OF
    }

    /** 属性在所属对象的数据集内绑定，不能单独赋予访问权限。 */
    public record Property(
            String id,
            String field,
            SemanticType semanticType,
            String role,
            @Nullable String unit) {}

    public record Ref(Kind kind, String id, long revision) {}

    public record OntologyKeyPair(String from, String to) {}

    /** 时间关系先保存声明。执行查询前还需验证区间和事实覆盖。 */
    public record TimeBinding(
            Mode mode,
            @Nullable String factTime,
            @Nullable String validFrom,
            @Nullable String validTo,
            @Nullable String zone,
            @Nullable String precision) {}

    public record OntologyRelation(
            Ref source,
            Ref target,
            List<OntologyKeyPair> keyPairs,
            Cardinality cardinality,
            boolean optional,
            TimeBinding timeBinding) {
        public OntologyRelation {
            keyPairs = Copies.list(keyPairs);
        }
    }

    /** 服务端为草稿分配身份，客户端不能指定新版本。 */
    public OntologyAsset withIdentity(String assetId, long rev) {
        return new OntologyAsset(
                assetId,
                rev,
                kind,
                key,
                label,
                domain,
                stewardRef,
                dataset,
                identityFields,
                grain,
                properties,
                occurredAt,
                subjects,
                metricRefs,
                relation,
                profile);
    }

    /** 只对结构完整的定义枚举依赖，审批和读取时均需校验目标版本。 */
    public List<Ref> references() {
        return relation == null ? subjects : List.of(relation.source(), relation.target());
    }
}

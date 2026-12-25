package io.staffos.query.acl;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.result.Lineage;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 数据离开平台前的检查：这个人能不能导出，结果里的字段允不允许导出。问数、分析台、看板和报告下载共用。 */
public final class ExportGuard {
    /** 会把字段内容带进结果的用途。筛选条件和时间不算。 */
    private static final Set<String> SHOWN = Set.of("METRIC", "DIMENSION");

    private final DatasetPolicies policies;
    private final SemanticRepository semantics;

    public ExportGuard(DatasetPolicies policies, SemanticRepository semantics) {
        this.policies = policies;
        this.semantics = semantics;
    }

    /**
     * 结果中出现的一个字段。
     *
     * @param dataset 数据集
     * @param field 字段
     */
    public record Used(String dataset, String field) {
        /** 这个用途是否会把字段内容带进结果。已脱敏的字段不算。 */
        public static boolean shown(String role, boolean masked) {
            return SHOWN.contains(role) && !masked;
        }
    }

    /** 是否有导出权限。 */
    public boolean allowed(Scope scope) {
        ExportAccess access = policies.exports(scope.tenant());
        return !access.restricted() || scope.isAdmin() || access.allowed().includes(scope);
    }

    /** 没有导出权限时拒绝。 */
    public void require(Scope scope) {
        if (!allowed(scope)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "你没有导出权限，如需导出请联系平台管理员");
        }
    }

    /** 核对导出权限，以及查询结果用到的字段。 */
    public void check(Lineage lineage, Scope scope) {
        check(
                lineage.fields().stream()
                        .filter(f -> Used.shown(f.role(), f.masked()))
                        .map(f -> new Used(f.dataset(), f.fieldKey()))
                        .toList(),
                lineage.fields().isEmpty() ? lineage.datasets() : List.of(),
                lineage.unverified(),
                scope);
    }

    /**
     * 核对导出权限和字段密级。
     *
     * @param fields 结果用到的字段
     * @param untraced 没有记录字段的数据集，限制了导出密级时无法核对，按不能导出处理
     * @param sql 是否来自探索式 SQL，没有字段记录
     */
    public void check(
            Collection<Used> fields, Collection<String> untraced, boolean sql, Scope scope) {
        require(scope);
        Map<String, Integer> levels = policies.exports(scope.tenant()).levels();
        if (levels.isEmpty()) {
            return;
        }
        if (sql) {
            throw denied("部分数据集限制了可以导出的字段密级，SQL 查询结果无法核对，请改用问数或自助分析导出");
        }
        if (untraced.stream().anyMatch(levels::containsKey)) {
            throw denied("数据集限制了可以导出的字段密级，这份结果没有字段记录，不能导出");
        }
        SemanticModel model = semantics.current(scope);
        for (var limit : levels.entrySet()) {
            Set<String> names = new LinkedHashSet<>();
            for (Used u : fields) {
                if (u.dataset().equals(limit.getKey())) {
                    var ds = model.dataset(u.dataset());
                    var field = ds.flatMap(d -> d.field(u.field()));
                    if (field.isEmpty()) {
                        throw denied("数据集在查询后有调整，请重新查询后再导出");
                    }
                    if (field.get().sensitivity() > limit.getValue()) {
                        names.add(label(model, field.get()));
                    }
                }
            }
            if (!names.isEmpty()) {
                String ds = model.dataset(limit.getKey()).orElseThrow().name();
                throw denied(
                        "「%s」最高允许导出密级 %d 的字段，%s超出限制。去掉后可以导出"
                                .formatted(
                                        ds,
                                        limit.getValue(),
                                        "「" + String.join("」「", names) + "」"));
            }
        }
    }

    private static String label(SemanticModel model, DatasetField f) {
        String dimension = f.dimension();
        if (dimension != null) {
            return model.dimension(dimension).map(Dimension::name).orElse(f.key());
        }
        return f.description().isBlank() ? f.key() : f.description();
    }

    private static BiException denied(String message) {
        return new BiException(ErrorCode.PERMISSION_DENIED, message);
    }
}

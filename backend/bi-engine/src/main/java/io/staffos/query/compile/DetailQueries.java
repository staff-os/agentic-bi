package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.mask.MaskPattern;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.compile.SemanticCompiler.Branch;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import java.util.Map;

/** Which queries may list single rows instead of aggregates. */
final class DetailQueries {
    private DetailQueries() {}

    /** 只投影已授权的可加指标原字段。口径内筛选、脱敏和复合计算不能被展开。 */
    static void validate(
            SemanticQuery q,
            List<Branch> branches,
            List<BoundMetric> metrics,
            Map<String, MaskPattern> masks) {
        var detailTime = q.time();
        if (branches.size() != 1
                || metrics.size() != 1
                || !masks.isEmpty()
                || q.having() != null
                || !q.derived().isEmpty()
                // 明细按天查询时显示原始时间，更粗的粒度会改写时间。
                || detailTime != null
                        && (detailTime.grain() != null && !"day".equals(detailTime.grain())
                                || !detailTime.compare().isEmpty())
                || q.effectiveOptions().nullFill() != null) {
            throw invalid();
        }
        var m = metrics.getFirst();
        var c = m.caliber();
        var a = c.aggregation();
        if (a == null
                || a.fn() != AggFunction.SUM
                || c.additivity() != Additivity.ADDITIVE
                || !c.filters().isEmpty()
                || !keepsRows(m)
                || m.dataset().customSql()) {
            throw invalid();
        }
        var f = m.dataset().field(a.field()).orElseThrow(DetailQueries::invalid);
        if (f.calculated() || f.semanticType() != SemanticType.MEASURE || f.sensitivity() > 0) {
            throw invalid();
        }
    }

    /** 左关联维表不会减少原始记录。内关联会丢行，一对多会重复，都不能称为明细。 */
    private static boolean keepsRows(BoundMetric m) {
        return m.dataset().joins().stream()
                .allMatch(j ->
                        j.type() == JoinType.LEFT && j.cardinality() != Cardinality.ONE_TO_MANY);
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_QUERY, "明细只支持无内置筛选且可直接展示的原子度量");
    }
}

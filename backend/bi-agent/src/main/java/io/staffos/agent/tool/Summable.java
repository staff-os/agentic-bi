package io.staffos.agent.tool;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberResolver;

/** 指标按维度拆开后，各取值能不能相加得到总数。只有能相加时，贡献度才有意义。 */
final class Summable {
    private Summable() {}

    static boolean of(SemanticModel model, String metric, Scope scope) {
        MetricCaliber c =
                new CaliberResolver().resolve(model, metric, null, scope.userId()).caliber();
        if (c.isRatio() || c.additivity() == Additivity.NON_ADDITIVE) {
            return false;
        }
        // 最大值、最小值在时间上算半可加，但各取值的最大值相加不是总体的最大值。
        var a = c.aggregation();
        return a == null || a.fn() != AggFunction.MIN && a.fn() != AggFunction.MAX;
    }
}

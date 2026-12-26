package io.staffos.query.result;

import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Dataset;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 只读质量端口。参数来自本次编译使用的语义快照，不再按当前目录猜测历史绑定。 */
@FunctionalInterface
public interface QualityLookup {
    QualityLookup NONE = (scope, targets, version) -> null;

    @Nullable QueryQuality assess(Scope scope, List<Target> targets, String version);

    /** 本期和各对比期可能重叠，汇总时按同一数据集取日期并集。 */
    record Target(
            String dataset,
            String source,
            String binding,
            boolean primaryTime,
            String zone,
            List<ResolvedTime.Period> periods) {
        public Target {
            periods = List.copyOf(periods);
        }
    }

    /** 将数据集的物理绑定、字段、关联及分段定义一起固定，不将物理信息暴露给调用方。 */
    static String binding(Dataset dataset) {
        return Hashing.sha256(dataset.toString());
    }
}

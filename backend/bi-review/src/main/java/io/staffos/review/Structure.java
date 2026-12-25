package io.staffos.review;

import java.util.List;

/**
 * 归因逻辑的检查结果。
 *
 * @param findings 发现的问题
 * @param partial 逐层定位的最终取值只解释了不到一半的变化
 */
public record Structure(List<Finding> findings, boolean partial) {
    /** 没有检查，或没有发现问题。 */
    public static final Structure CLEAN = new Structure(List.of(), false);

    /** 检查项。 */
    public enum Check {
        /** 证据含有贡献度，却没有说明是怎样拆解的。 */
        DECLARED,
        /** 各取值合计等于总数。 */
        CLOSURE,
        /** 取值不重复，并且全部列出。 */
        COVERAGE,
        /** 贡献度计算正确，结论里的取值确实变化最大。 */
        CONTRIBUTION,
        /** 不可相加的指标没有贡献度，也没有逐层定位。 */
        SUMMABLE,
        /** 总变化计算正确，变化不显著时不写原因。 */
        SIGNIFICANCE,
        /** 逐层定位的每一层都成立，并写明占总变化的比例。 */
        LAYERS,
        /** 写成主要原因的事件与定位结果一致。 */
        CAUSE
    }

    /** 一个问题和发现它的检查项。 */
    public record Finding(Check check, ReviewResult.Issue issue) {}

    public Structure {
        findings = io.staffos.common.Copies.list(findings);
    }
}

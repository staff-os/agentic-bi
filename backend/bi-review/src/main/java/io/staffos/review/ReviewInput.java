package io.staffos.review;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * 审查的全部输入。
 *
 * @param report 要发布的报告
 * @param asked 问题要求的日期，没有写明时为空
 * @param fixed 问题已限定的维度取值
 * @param shapes 各证据表的含义
 * @param supporting 只供核对的证据，不随报告发布
 * @param causes 写成主要原因的事件
 */
public record ReviewInput(
        AnalysisReport report,
        @Nullable Period asked,
        Map<String, List<String>> fixed,
        List<Shape> shapes,
        List<Evidence> supporting,
        List<Cause> causes) {
    public ReviewInput {
        fixed = io.staffos.common.Copies.map(fixed);
        shapes = io.staffos.common.Copies.list(shapes);
        supporting = io.staffos.common.Copies.list(supporting);
        causes = io.staffos.common.Copies.list(causes);
    }
}

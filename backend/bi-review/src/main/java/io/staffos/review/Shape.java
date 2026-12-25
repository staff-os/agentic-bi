package io.staffos.review;

import java.util.List;

/** 一张证据表的含义。只说明各列是什么，不给出计算结果，合计、占比和显著性由审查自己重算。 */
public sealed interface Shape {
    /** 说明的是哪张证据表。 */
    String evidenceId();

    /** 对应的指标。 */
    String metric();

    /**
     * 指标的总变化，列为 {@code metric}、{@code current}、{@code previous}、{@code change}。
     *
     * @param points 变化按百分点计算，否则按比例计算
     */
    record Total(String evidenceId, String metric, boolean points) implements Shape {}

    /**
     * 按一个维度拆解，列为维度列、{@code current}、{@code previous}、{@code delta}，可相加时还有 {@code
     * contribution}。结论里引用的取值视为变化最大的取值。
     *
     * @param dimension 维度
     * @param column 维度列名
     * @param summable 各取值可以相加得到总数
     * @param values 查询得到的取值总数
     * @param masked 取值已脱敏，不同取值可能显示相同
     */
    record Breakdown(
            String evidenceId,
            String metric,
            String dimension,
            String column,
            boolean summable,
            int values,
            boolean masked)
            implements Shape {}

    /** 逐层定位。证据表每行是一层，{@code layers} 按相同顺序给出该层取值所在的完整拆解表。 */
    record Path(String evidenceId, String metric, List<Layer> layers) implements Shape {
        public Path {
            layers = io.staffos.common.Copies.list(layers);
        }
    }

    /**
     * 逐层定位中的一层。
     *
     * @param siblings 该层全部取值所在的证据表
     * @param column 该表的维度列名
     */
    record Layer(String dimension, String siblings, String column) {}
}

package io.staffos.review;

/**
 * 审查自己的门槛，不从工具的输出读取。
 *
 * @param tolerance 数值的相对容差，0.005 表示 0.5%
 * @param ratioThreshold 按比例比较时，变化达到多少算显著
 * @param pointThreshold 按百分点比较时，变化达到多少算显著
 */
public record ReviewRules(double tolerance, double ratioThreshold, double pointThreshold) {
    /** 逐层定位最多几层。 */
    static final int MAX_LAYERS = 3;

    /** 第二层起，取值占上一层变化的比例至少为多少。最终取值占总变化的比例低于它时，可信度最高为中。 */
    static final double CONCENTRATED = 0.5;

    public static final ReviewRules DEFAULTS = new ReviewRules(0.005, 0.03, 0.002);
}

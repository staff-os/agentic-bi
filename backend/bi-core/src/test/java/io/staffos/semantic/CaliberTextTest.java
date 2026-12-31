package io.staffos.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberText;
import io.staffos.semantic.service.SemanticModelException;
import io.staffos.semantic.service.SemanticModelValidator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CaliberTextTest {
    private final SemanticModel model = DemoModel.load();

    private MetricCaliber caliber(String id) {
        return model.caliber(id).orElseThrow();
    }

    @Test
    void describesCalibersInPlainWords() {
        assertThat(CaliberText.describe(caliber("gmv@v2"), model))
                .isEqualTo("对「交易渠道日汇总」的 支付金额（元） 求和，只统计 是否测试账号 等于 0；按 统计日期 归入时间；可加");
        assertThat(CaliberText.describe(caliber("pay_cvr@v2"), model))
                .startsWith("对「交易渠道日汇总」计算 支付用户数 求和 ÷ 访问用户数 求和")
                .endsWith("不可加（合计按口径重新计算）");
        assertThat(CaliberText.describe(composite("gmv / order_cnt"), model))
                .isEqualTo("由 GMV ÷ 订单数 计算；合计与对比按各指标的合计重新计算");
    }

    @Test
    void listsWhatChangedBetweenVersions() {
        assertThat(CaliberText.diff(caliber("gmv@v1"), caliber("gmv@v2"), model))
                .containsExactly("过滤条件：新增「是否测试账号 等于 0」");
        assertThat(CaliberText.diff(caliber("gmv@v2"), caliber("gmv@v1"), model))
                .containsExactly("过滤条件：去掉「是否测试账号 等于 0」");
        assertThat(CaliberText.diff(null, caliber("gmv@v1"), model)).containsExactly("首个版本");
        assertThat(CaliberText.diff(caliber("gmv@v2"), caliber("gmv@v2"), model))
                .containsExactly("没有变化");
        MetricCaliber v2 = caliber("gmv@v2");
        MetricCaliber avg =
                new MetricCaliber(
                        "gmv@v3",
                        "gmv",
                        3,
                        "ds_trade",
                        new Aggregation(AggFunction.AVG, "pay_amount"),
                        null,
                        null,
                        v2.filters(),
                        "dt",
                        Additivity.NON_ADDITIVE,
                        "",
                        null,
                        null,
                        CaliberStatus.DRAFT,
                        null,
                        null,
                        null,
                        null,
                        null);
        assertThat(CaliberText.diff(v2, avg, model))
                .containsExactly("计算：支付金额（元） 求和 → 支付金额（元） 平均值", "可加性：可加 → 不可加（合计按口径重新计算）");
        assertThat(
                        CaliberText.diff(
                                composite("gmv / order_cnt"), composite("gmv / pay_cvr"), model))
                .containsExactly("表达式：GMV ÷ 订单数 → GMV ÷ 支付转化率");
    }

    @Test
    void readsExpressions() {
        assertThat(MetricExpression.metrics("gmv / order_cnt")).containsExactly("gmv", "order_cnt");
        assertThat(MetricExpression.metrics("(gmv - refund_amount) * 100 / gmv"))
                .containsExactly("gmv", "refund_amount");
        assertThat(MetricExpression.metrics("-gmv + 1.5")).containsExactly("gmv");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "100", "gmv +", "(gmv", "gmv; drop", "gmv ) ", "* gmv", "GMV"})
    void rejectsMalformedExpressions(String expr) {
        assertThatThrownBy(() -> MetricExpression.metrics(expr))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validatesCompositeMetrics() {
        SemanticModel ok = withComposite("aov", "gmv / order_cnt", List.of("gmv", "order_cnt"));
        new SemanticModelValidator().validate(ok);
        assertThatThrownBy(() ->
                        new SemanticModelValidator()
                                .validate(
                                        withComposite("aov", "gmv / nope", List.of("gmv", "nope"))))
                .isInstanceOf(SemanticModelException.class)
                .hasMessageContaining("nope is not an atomic metric");
        assertThatThrownBy(() ->
                        new SemanticModelValidator()
                                .validate(withComposite("aov", "gmv / order_cnt", List.of("gmv"))))
                .hasMessageContaining("order_cnt is not listed in depends_on");
        assertThatThrownBy(() ->
                        new SemanticModelValidator()
                                .validate(withComposite("aov", "gmv /", List.of("gmv"))))
                .hasMessageContaining("表达式不完整");
    }

    private MetricCaliber composite(String expr) {
        return new MetricCaliber(
                "aov@v1",
                "aov",
                1,
                "",
                null,
                null,
                null,
                List.of(),
                "",
                Additivity.NON_ADDITIVE,
                "",
                null,
                null,
                CaliberStatus.ACTIVE,
                "ada",
                expr,
                null,
                null,
                null);
    }

    private SemanticModel withComposite(String key, String expr, List<String> deps) {
        return model.toBuilder()
                .putMetric(
                        new Metric(
                                key,
                                "客单价",
                                List.of(),
                                "",
                                "trade",
                                MetricType.COMPOSITE,
                                "CNY",
                                "currency",
                                Polarity.HIGHER_BETTER,
                                key + "@v1",
                                "sam",
                                deps,
                                null))
                .putCaliber(composite(expr))
                .build();
    }

    @Test
    void unusedFilterValuesStayOut() {
        FieldFilter f = new FieldFilter("channel", "is_null", List.of());
        MetricCaliber v2 = caliber("gmv@v2");
        MetricCaliber withNull = v2.nextDraft(3, List.of(f), "试一下");
        assertThat(CaliberText.diff(v2, withNull, model))
                .contains("过滤条件：新增「成交渠道 为空」", "过滤条件：去掉「是否测试账号 等于 0」");
    }
}

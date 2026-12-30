package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SpokenEvidenceTest {
    private static final Scope USER = DemoModel.steward("sam");
    private static final AgentFixture F = new AgentFixture();

    private static SemanticModel model(String subject, String amount) {
        var builder = F.semantics.current(USER).toBuilder();
        BusinessMeasuresTest.add(builder, "entries", subject + "记录数", "条", "dt", AggFunction.COUNT);
        BusinessMeasuresTest.add(builder, "work", amount, "小时", "visit_user_cnt", AggFunction.SUM);
        return builder.build();
    }

    private static ParseOutcome.Understood read(String text, SemanticModel model) {
        return SpokenQuery.read(
                text, model, model.dataset("ds_trade").orElseThrow(), USER, F.queries);
    }

    @ParameterizedTest
    @ValueSource(strings = {"灯具检修", "会展布置", "水闸巡查"})
    void coupledCountAndMeasurementUseTheOnlyCompatibleSum(String subject) {
        var model = model(subject, "作业时长");
        var query = read("上周多少条" + subject + "记录，一共多少小时", model);
        assertThat(query).isNotNull();
        assertThat(query.frame().metrics()).containsExactly("entries", "work");
        assertThat(read("上周多少条" + subject + "记录，一共多少秒", model)).isNull();
        assertThat(read("上周只看隐藏人员多少条" + subject + "记录，一共多少小时", model)).isNull();
        var builder = model.toBuilder();
        BusinessMeasuresTest.add(builder, "second", "返工时长", "小时", "pay_user_cnt", AggFunction.SUM);
        assertThat(read("上周多少条" + subject + "记录，一共多少小时", builder.build())).isNull();
    }

    @Test
    void qualifiedUnitsCannotBeDividedByUnrelatedCounts() {
        var model = model("展位拆除", "布展时长");
        assertThat(read("上周平均每条展位拆除记录布展时长", model)).isNotNull();
        assertThat(read("上周平均每位督办人布展时长", model)).isNull();
        assertThat(read("上周平均每条展位拆除记录布展时长多少公斤", model)).isNull();
    }

    @Test
    void publishedAliasesStayScopedAndAmbiguityNeverChoosesTheFirstDimension() {
        var model = model("亮化", "维护时长");
        var builder = model.toBuilder();
        var channel = model.dimension("channel").orElseThrow();
        builder.putDimension(alias(channel, "设备类别"));
        var query = read("上周按设备类别看维护时长", builder.build());
        assertThat(query).isNotNull();
        assertThat(query.frame().dimensions()).containsExactly("channel");
        builder.putDimension(alias(model.dimension("province").orElseThrow(), "设备类别"));
        assertThat(read("上周按设备类别看维护时长", builder.build())).isNull();
    }

    @Test
    void activitiesCannotBorrowAProfitCostOrUnrelatedMeasure() {
        var builder =
                F.semantics.current(USER).toBuilder().removeMetric("pay_cvr").removeMetric("gmv");
        BusinessMeasuresTest.add(builder, "debit", "销售成本", "元", "refund_amount", AggFunction.SUM);
        BusinessMeasuresTest.add(builder, "outgoing", "交易退款额", "元", "pay_amount", AggFunction.SUM);
        assertThat(read("上周卖了多少钱", builder.build())).isNull();
    }

    private static Dimension alias(Dimension d, String word) {
        return new Dimension(
                d.key(), d.name(), List.of(word), d.domain(), d.type(), d.parent(), d.values());
    }
}

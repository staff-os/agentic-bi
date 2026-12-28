package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** 字段单位从任一入口声明，都不能覆盖早先读到的冲突证据。 */
class ModelEvidenceTest {
    @Test
    void energyAliasesDoNotImplyPowerOrAnEquivalentNumericScale() {
        assertThat(UnitClaims.agree("千瓦时", "v_kwh", "计量值（度）")).isTrue();
        assertThat(UnitEvidence.same("KWH", "度")).isTrue();
        assertThat(UnitEvidence.same("千瓦", "千瓦时")).isFalse();
        assertThat(UnitClaims.agree("千瓦时", "v_mwh", "计量值（度）")).isFalse();
        assertThat(UnitClaims.agree("kW", "v_kwh", "计量值（度）")).isFalse();
    }

    @Test
    void ordinaryNotesCannotChangeThePriceDenominatorOrUndoPriceEvidence() {
        var field =
                new DatasetSpec.FieldSpec(
                        "rate",
                        "f",
                        "rate",
                        "DECIMAL",
                        io.staffos.semantic.model.Enums.SemanticType.MEASURE,
                        "货品单价（元/瓶）",
                        "货品单价（元/箱）",
                        0,
                        false,
                        null,
                        false,
                        null);
        assertThatThrownBy(() -> PriceBasis.read(field, field.name(), field.name(), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PriceBasis.read(field, "货品金额（元）", "货品单价（元）", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(MetricIdeas.blocksSum("期末余额（元）")).isTrue();
        assertThat(MetricIdeas.blocksSum("人数（人）")).isTrue();
        assertThat(MetricIdeas.blocksSum("支付金额（元）")).isFalse();
    }

    @Test
    void exactNotesCanSupplyUnitsWithoutTransferringThemBetweenFields() {
        assertThat(FileMeasure.read("办理耗时", "办理耗时", "办理耗时（秒）"))
                .isEqualTo(new FileMeasure("办理耗时", "秒"));
        assertThat(FileMeasure.read("办理耗时", "办理耗时", "预约耗时（秒）"))
                .isEqualTo(new FileMeasure("办理耗时", ""));
        assertThat(FileMeasure.read("办理耗时", "办理耗时（分钟）", "办理耗时（秒）")).isNull();
    }

    @Test
    void pricingRequiresTheSamePieceKindOrAnEstablishedPhysicalConversion() {
        assertThat(PriceBasis.compatible("瓶", "瓶")).isTrue();
        assertThat(PriceBasis.compatible("瓶", "箱")).isFalse();
        assertThat(PriceBasis.compatible("斤", "公斤")).isFalse();
        assertThat(PriceBasis.compatible("毫升", "升")).isTrue();
        assertThat(PriceBasis.compatible("秒", "分钟")).isTrue();
        assertThat(PriceBasis.compatible("克", "升")).isFalse();
        assertThat(PriceBasis.compatible("人", "人")).isFalse();
        assertThat(PriceBasis.compatible("未知", "未知")).isFalse();
    }

    @Test
    void declarationsAreComparedEvenWhenHeaderAlreadyContainsABusinessName() {
        for (String conflicting :
                new String[] {
                    "单位：美元", "服务费（美元）", "结算币种：USD", "USD", "单位=美元", "单位：万元", "单位：元；币种：USD"
                }) {
            assertThat(FileMeasure.read("服务费（元）", "服务费（元）", conflicting)).as(conflicting).isNull();
        }
        assertThat(FileMeasure.read("服务费（元）", "服务费（元）", "服务费（人民币元）"))
                .isEqualTo(new FileMeasure("服务费", "元"));
    }

    @Test
    void conflictingScaleDoesNotDependOnNameOrDeclarationOrder() {
        assertThat(FileMeasure.read("总重量", "总重量_kg", "总重量（克）")).isNull();
        assertThat(FileMeasure.read("支出金额", "支出金额_USD", "单位：元")).isNull();
        assertThat(FileMeasure.read("费用（元）", "费用（欧元）", "单位：元")).isNull();
        assertThat(FileMeasure.read("费用", "费用（万元）（元）", "")).isNull();
        assertThat(FileMeasure.read("重量_kg", "重量（公斤）", "单位：千克")).isNotNull();
        assertThat(FileMeasure.read("成本（元）", "成本", "期间累计情况待确认")).isNotNull();
    }
}

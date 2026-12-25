package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 单位自带「万」时，条件的写法必须能按原值读回。 */
class ThresholdUnitsTest {
    @Test
    void scaledUnitsKeepTheirValue() {
        var limit = new Threshold("amount", "gt", new BigDecimal("50000"));
        assertThat(limit.text(false, "", "万元")).isEqualTo("超过50000万元");
        assertThat(limit.text(false, "", "元")).isEqualTo("超过5万");
        assertThat(Threshold.scale("万元")).isEqualByComparingTo("10000");
        assertThat(Threshold.scale("千克")).isEqualByComparingTo("1");
        assertThat(Threshold.scale("")).isEqualByComparingTo("1");
    }
}

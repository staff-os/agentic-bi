package io.staffos.monitor;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.compile.OutputColumn;
import org.junit.jupiter.api.Test;

class ValuesTest {
    private static String change(double value, String name, String format, String unit) {
        return Values.cell(
                value,
                new OutputColumn(name, "compare", "metric:x", "x", null, unit, format, "wow"));
    }

    /** 转化率的变化是百分点，客单价的变化是差额，其他指标的变化是百分比。 */
    @Test
    void changesAreShownInTheirOwnUnit() {
        assertThat(change(-0.011, "pay_cvr_wow_diff", "percent", "%")).isEqualTo("-1.10pp");
        assertThat(change(5.2, "aov_wow_diff", "currency", "CNY")).isEqualTo("+¥5.20");
        assertThat(change(-3, "users_wow_diff", "number", "人")).isEqualTo("-3");
        assertThat(change(0.1, "gmv_wow", "percent", "CNY")).isEqualTo("+10.00%");
    }
}

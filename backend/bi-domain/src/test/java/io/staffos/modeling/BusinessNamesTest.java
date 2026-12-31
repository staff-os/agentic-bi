package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 列注释里的名称、单位和状态码，以及由注释推导的业务名称。 */
class BusinessNamesTest {
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "电费（元）|电费|元",
                "充电量(度)|充电量|度",
                "合同金额（万元）|合同金额|万元",
                "间夜数（晚）|间夜数|晚",
                "授课数（课时）|授课数|课时",
                "印刷数量（册）|印刷数量|册",
                "备注（选填）|备注（选填）|''",
                "客户名称|客户名称|''"
            })
    void readsTheNameAndUnit(String remarks, String name, String unit) {
        var c = ColumnComment.of(remarks);
        assertThat(c.name()).isEqualTo(name);
        assertThat(c.unit()).isEqualTo(unit);
        assertThat(c.codes()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "支付状态：0-未支付 1-已支付 2-已退款",
                "支付状态，0=未支付，1=已支付，2=已退款",
                "支付状态(0:未支付,1:已支付,2:已退款)"
            })
    void readsStatusCodes(String remarks) {
        var c = ColumnComment.of(remarks);
        assertThat(c.name()).isEqualTo("支付状态");
        assertThat(c.codes())
                .containsExactly(
                        new ColumnComment.Code("0", "未支付"),
                        new ColumnComment.Code("1", "已支付"),
                        new ColumnComment.Code("2", "已退款"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"结算方式（1现金 2转账 3月结）", "结算方式:1现金,2转账,3月结", "结算方式 1现金2转账3月结"})
    void readsCodesWrittenWithoutASeparator(String remarks) {
        var c = ColumnComment.of(remarks);
        assertThat(c.name()).isEqualTo("结算方式");
        assertThat(c.codes())
                .containsExactly(
                        new ColumnComment.Code("1", "现金"),
                        new ColumnComment.Code("2", "转账"),
                        new ColumnComment.Code("3", "月结"));
    }

    /** 数量、日期和不连续的序号都不是取值。 */
    @ParameterizedTest
    @ValueSource(strings = {"规格（1箱 2件）", "账期（30天 60天）", "班次（1早班 3晚班）", "楼层（2楼 3楼）", "结算方式（1现金）"})
    void quantitiesAreNotCodes(String remarks) {
        assertThat(ColumnComment.of(remarks).codes()).isEmpty();
    }

    @Test
    void blankCommentsSayNothing() {
        assertThat(ColumnComment.of(null).name()).isEmpty();
        assertThat(FieldNames.noun(null)).isEmpty();
        assertThat(FieldNames.noun("order table")).isEmpty();
    }

    @Test
    void namesWhatATableRecordsAndTheRoleOfAKey() {
        assertThat(FieldNames.noun("充电订单表")).isEqualTo("充电订单");
        assertThat(FieldNames.noun("客户档案")).isEqualTo("客户");
        assertThat(FieldNames.master("场站信息表")).isTrue();
        assertThat(FieldNames.role("始发网点ID", "网点ID", "网点")).isEqualTo("始发");
        assertThat(FieldNames.role("网点ID", "网点ID", "网点")).isEmpty();
        assertThat(FieldNames.synonyms("所在城市")).isEqualTo(List.of("城市"));
        assertThat(FieldNames.synonyms("客户名称")).isEqualTo(List.of("客户"));
    }

    @ParameterizedTest
    @CsvSource({"hotel_id,0", "hotel_name,0", "hotel_tel,3", "tel,3", "contact_tel,3", "mobile,3"})
    void hotelIsNotAPhoneNumber(String column, int level) {
        assertThat(FieldInference.sensitivity(column)).isEqualTo(level);
    }
}

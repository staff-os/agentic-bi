package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.LogicalView;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 数据集以逻辑视图标识作主表时，查询读取视图登记的 SQL，默认过滤仍然生效。 */
class LogicalViewQueryTest {
    private static final String QUERY =
            "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}";

    @Test
    void aDatasetReadsTheRegisteredSql() {
        var f =
                new QueryFixture(
                        DatasetPolicies.NONE,
                        model -> {
                            var ds = model.dataset("ds_trade").orElseThrow();
                            return model.toBuilder()
                                    .putLogicalView(
                                            new LogicalView(
                                                    "search_trade",
                                                    "搜索渠道交易",
                                                    "",
                                                    ds.domain(),
                                                    ds.dataSource(),
                                                    "SELECT * FROM fct_trade_di WHERE channel ="
                                                            + " '搜索'",
                                                    List.of(),
                                                    "sam",
                                                    1L))
                                    .own(
                                            Owned.LOGICAL_VIEW,
                                            "search_trade",
                                            DemoModel.admin("root").tenant())
                                    .putDataset(
                                            new Dataset(
                                                    ds.key(),
                                                    ds.name(),
                                                    ds.domain(),
                                                    ds.type(),
                                                    ds.grain(),
                                                    ds.dataSource(),
                                                    "search_trade",
                                                    ds.baseAlias(),
                                                    ds.joins(),
                                                    ds.timeField(),
                                                    ds.freshnessSla(),
                                                    ds.fields(),
                                                    ds.baseSql(),
                                                    ds.family(),
                                                    List.of(
                                                            new FieldFilter(
                                                                    "is_test_account",
                                                                    "eq",
                                                                    List.of("0")))))
                                    .build();
                        });
        double expected =
                new JdbcTemplate(f.dataSource)
                        .queryForObject(
                                "SELECT SUM(pay_amount) FROM fct_trade_di WHERE channel = '搜索' AND"
                                        + " is_test_account = 0 AND dt BETWEEN '2026-12-07' AND"
                                        + " '2026-12-13'",
                                Double.class);
        var rows = f.service.execute(Q.of(QUERY), DemoModel.admin("root")).rows();
        assertThat(expected).isPositive();
        assertThat(((Number) rows.getFirst().get("gmv")).doubleValue()).isEqualTo(expected);
    }
}

package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.datasource.jdbc.CaseExpressionWriter.UnsupportedRule;
import io.staffos.datasource.jdbc.MetricRuleReader.Aggregate;
import io.staffos.datasource.jdbc.MetricRuleReader.Condition;
import io.staffos.datasource.jdbc.MetricRuleReader.Pair;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.List;
import org.junit.jupiter.api.Test;

class MetricRuleReaderTest {

    /** 字段标识写成「表_列」，便于看出列对应到了哪张表。 */
    private static MetricRuleReader reader(String sql) {
        return new MetricRuleReader(
                QueryRuleExtractor.extractUnchecked(sql), (table, column) -> table + "_" + column);
    }

    private static MetricRuleReader.Formula formula(String select) {
        return reader("SELECT " + select + " AS m FROM orders o").formula("m");
    }

    private static MetricRuleReader.Conditions where(String where) {
        return reader("SELECT SUM(o.amount) AS m FROM orders o WHERE " + where)
                .conditions("orders_dt");
    }

    @Test
    void readsAggregates() {
        assertThat(formula("SUM(o.amount)").value())
                .isEqualTo(new Aggregate(AggFunction.SUM, "orders_amount", null));
        assertThat(formula("COUNT(DISTINCT o.user_id)").value())
                .isEqualTo(new Aggregate(AggFunction.COUNT_DISTINCT, "orders_user_id", null));
        assertThat(formula("SUM(o.price * o.qty)").value())
                .isEqualTo(new Aggregate(AggFunction.SUM, null, "[orders_price] * [orders_qty]"));
        for (String every : List.of("COUNT(*)", "COUNT(1)")) {
            assertThat(formula(every).value())
                    .isEqualTo(new Aggregate(AggFunction.COUNT, null, null));
        }
    }

    @Test
    void readsRatiosWithoutTheirDecimalAndZeroGuards() {
        for (String ratio :
                List.of(
                        "SUM(o.a) / SUM(o.b)",
                        "SUM(o.a) * 1.0 / NULLIF(SUM(o.b), 0)",
                        "1.0 * SUM(o.a) / SUM(o.b)")) {
            var f = formula(ratio);
            assertThat(f.value().field()).as(ratio).isEqualTo("orders_a");
            assertThat(f.denominator()).as(ratio).isNotNull();
            assertThat(f.denominator().field()).as(ratio).isEqualTo("orders_b");
        }
        // 除数为 0 以外的替换会改变结果。
        assertThatThrownBy(() -> formula("SUM(o.a) / NULLIF(SUM(o.b), 5)"))
                .isInstanceOf(UnsupportedRule.class);
        assertThatThrownBy(() -> formula("100.0 * SUM(o.a) / SUM(o.b)")).hasMessageContaining("倍数");
    }

    @Test
    void refusesOtherFormulas() {
        assertThatThrownBy(() -> formula("SUM(DISTINCT o.a)")).hasMessageContaining("DISTINCT");
        assertThatThrownBy(() -> formula("COUNT(DISTINCT o.a, o.b)")).hasMessageContaining("多列");
        assertThatThrownBy(() -> formula("ROUND(SUM(o.a), 2)")).hasMessageContaining("只支持");
        assertThatThrownBy(() -> formula("o.a")).hasMessageContaining("只支持");
        assertThatThrownBy(() -> reader("SELECT SUM(a) FROM orders").formula("sum_metric"))
                .hasMessageContaining("AS");
        assertThatThrownBy(() -> reader("SELECT SUM(a) AS m, SUM(b) AS m FROM orders").formula("m"))
                .hasMessageContaining("同名");
    }

    @Test
    void refusesClausesAndCountsThatCannotBeKept() {
        // 分组后的条件会让部分分组没有结果，指标表达不了。
        assertThatThrownBy(() ->
                        reader("SELECT SUM(o.a) AS m FROM orders o HAVING SUM(o.a) > 100")
                                .formula("m"))
                .hasMessageContaining("HAVING");
        assertThatThrownBy(() ->
                        reader(
                                        "SELECT o.kind, SUM(o.a) AS m FROM orders o GROUP BY o.kind"
                                                + " HAVING COUNT(*) > 1")
                                .formula("m"))
                .hasMessageContaining("HAVING");
        // COUNT(r.*) 不计未匹配的行，与 COUNT(*) 不同。
        assertThatThrownBy(() ->
                        reader(
                                        "SELECT COUNT(r.*) AS m FROM orders o LEFT JOIN regions r"
                                                + " ON o.rid = r.id")
                                .formula("m"))
                .hasMessageContaining("r.*");
        // 聚合自带的条件、窗口和抽样也会改变结果。
        for (String select :
                List.of("SUM(o.a) FILTER (WHERE o.b = 1)", "SUM(o.a) OVER (PARTITION BY o.b)")) {
            assertThatThrownBy(() -> formula(select))
                    .as(select)
                    .isInstanceOf(UnsupportedRule.class);
        }
        assertThatThrownBy(() ->
                        reader("SELECT SUM(o.a) AS m FROM orders TABLESAMPLE BERNOULLI(10) o")
                                .joins("orders"))
                .isInstanceOf(RuntimeException.class);
        // 没有引用列的表达式无法成为计算字段。
        assertThatThrownBy(() -> formula("SUM(1)")).hasMessageContaining("没有引用");
        assertThatThrownBy(() -> formula("COUNT(NULL)")).hasMessageContaining("没有引用");
    }

    @Test
    void readsEveryCondition() {
        assertThat(where("o.status IN (1, -2) AND o.kind <> 'x' AND o.gone IS NULL").filters())
                .containsExactly(
                        new Condition("orders_status", "in", List.of("1", "-2"), true),
                        new Condition("orders_kind", "ne", List.of("x"), false),
                        new Condition("orders_gone", "is_null", List.of(), false));
        for (String bad :
                List.of(
                        "o.a = 1 OR o.b = 2",
                        "o.a IS NOT NULL",
                        "o.a = o.b",
                        "o.a = NULL",
                        "o.a IN (1, 'x')",
                        "o.a IN (SELECT id FROM t)",
                        "o.a BETWEEN 1 AND 2",
                        "UPPER(o.a) = 'X'",
                        "o.a = 'x\\y'")) {
            assertThatThrownBy(() -> where(bad)).as(bad).isInstanceOf(UnsupportedRule.class);
        }
    }

    @Test
    void onlyContinuousRangesOfTheTimeFieldAreLeftToTheQuery() {
        for (String range :
                List.of(
                        "o.dt >= '2026-01-01' AND o.dt < '2026-02-01'",
                        "o.dt BETWEEN DATE '2026-01-01' AND CURRENT_DATE",
                        "'2026-01-01' <= o.dt")) {
            var c = where(range);
            assertThat(c.period()).as(range).isTrue();
            assertThat(c.filters()).as(range).isEmpty();
        }
        // 排除某天、不连续的日期和最新分区都不是查询的日期范围。
        assertThat(where("o.dt <> '2026-11-11'").period()).isFalse();
        assertThat(where("o.dt IN ('2026-01-01', '2026-03-01')").period()).isFalse();
        assertThatThrownBy(() -> where("o.dt = (SELECT MAX(dt) FROM orders)"))
                .isInstanceOf(UnsupportedRule.class);
        assertThatThrownBy(() -> where("o.dt NOT BETWEEN '2026-01-01' AND '2026-02-01'"))
                .isInstanceOf(UnsupportedRule.class);
    }

    @Test
    void readsJoinsFromTheBaseTable() {
        var joins =
                reader(
                                "SELECT SUM(o.a) AS m FROM orders o"
                                        + " LEFT JOIN shops s ON s.id = o.shop_id AND o.org = s.org"
                                        + " JOIN regions r ON o.region = r.code")
                        .joins("orders");
        assertThat(joins).hasSize(2);
        assertThat(joins.get(0).lookup()).isEqualTo("shops");
        assertThat(joins.get(0).inner()).isFalse();
        assertThat(joins.get(0).keys())
                .containsExactly(new Pair("shop_id", "id"), new Pair("org", "org"));
        assertThat(joins.get(1).inner()).isTrue();
        for (String from :
                List.of(
                        "shops s LEFT JOIN orders o ON o.shop_id = s.id",
                        "orders o FULL JOIN shops s ON o.shop_id = s.id",
                        "orders o JOIN shops s USING (shop_id)",
                        "orders o CROSS JOIN shops s",
                        "orders o JOIN shops s ON o.shop_id = s.id JOIN cities c ON s.city = c.id",
                        "orders o JOIN shops s ON o.shop_id = s.id JOIN shops t ON o.org = t.id",
                        "orders o JOIN (SELECT id FROM shops) s ON o.shop_id = s.id",
                        "shops s")) {
            assertThatThrownBy(() -> reader("SELECT COUNT(*) AS m FROM " + from).joins("orders"))
                    .as(from)
                    .isInstanceOf(UnsupportedRule.class);
        }
        assertThatThrownBy(() ->
                        reader("WITH t AS (SELECT * FROM orders) SELECT COUNT(*) AS m FROM t")
                                .joins("orders"))
                .hasMessageContaining("公用表表达式");
    }
}

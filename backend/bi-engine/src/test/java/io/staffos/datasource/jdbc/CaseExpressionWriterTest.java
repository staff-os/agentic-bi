package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.datasource.jdbc.CaseExpressionWriter.UnsupportedRule;
import org.junit.jupiter.api.Test;

class CaseExpressionWriterTest {

    /** 字段标识写成「表_列」，便于看出列对应到了哪张表。 */
    private static String write(String caseSql, String from) {
        var extracted =
                QueryRuleExtractor.extractUnchecked("SELECT " + caseSql + " AS tier FROM " + from);
        return CaseExpressionWriter.write(
                extracted, "tier", (table, column) -> table + "_" + column);
    }

    private static String condition(String sql) {
        String text = write("CASE WHEN " + sql + " THEN 'y' END", "orders o");
        assertThat(text).startsWith("CASE WHEN ").endsWith(" THEN 'y' END");
        return text.substring("CASE WHEN ".length(), text.length() - " THEN 'y' END".length());
    }

    @Test
    void writesColumnsAsFieldReferences() {
        assertThat(
                        write(
                                "CASE WHEN o.channel = '直播' THEN '内容' ELSE o.channel END",
                                "public.orders AS o"))
                .isEqualTo("CASE WHEN [orders_channel] = '直播' THEN '内容' ELSE [orders_channel] END");
        assertThat(write("CASE channel WHEN 'a' THEN 1 WHEN 'b' THEN -2 END", "orders"))
                .isEqualTo(
                        "CASE WHEN [orders_channel] = 'a' THEN 1 WHEN [orders_channel] = 'b' THEN"
                                + " -2 END");
        assertThat(
                        write(
                                "CASE WHEN s.kind = 1 THEN 'x' ELSE 'y' END",
                                "orders o JOIN shops s ON o.shop_id = s.id"))
                .contains("[shops_kind] = 1");
    }

    @Test
    void keepsTheMeaningOfConditions() {
        assertThat(condition("a = 1 AND (b = 2 OR c <> 3) AND NOT (d >= 4)"))
                .isEqualTo(
                        "[orders_a] = 1 AND ([orders_b] = 2 OR [orders_c] <> 3) AND NOT ([orders_d]"
                                + " >= 4)");
        assertThat(condition("a IN ('x', 'y') OR b NOT IN (1, 2)"))
                .isEqualTo("[orders_a] IN ('x', 'y') OR [orders_b] NOT IN (1, 2)");
        assertThat(condition("a IS NULL AND b IS NOT NULL"))
                .isEqualTo("[orders_a] IS NULL AND [orders_b] IS NOT NULL");
        assertThat(condition("a BETWEEN 1 AND 5 AND b NOT BETWEEN 2 AND 3"))
                .isEqualTo(
                        "([orders_a] >= 1 AND [orders_a] <= 5) AND ([orders_b] < 2 OR [orders_b] >"
                                + " 3)");
        assertThat(condition("(a + b) * 2 > 10")).isEqualTo("(([orders_a] + [orders_b]) * 2) > 10");
        assertThat(condition("COALESCE(a, 0) = 0")).isEqualTo("COALESCE([orders_a], 0) = 0");
    }

    @Test
    void leavesTextAlone() {
        // 文本里的「s.」和引号不是列引用。
        assertThat(condition("a = 'it''s o.channel `x`'"))
                .isEqualTo("[orders_a] = 'it''s o.channel `x`'");
    }

    @Test
    void refusesWhatACalculatedFieldCannotExpress() {
        assertThatThrownBy(() -> condition("a LIKE 'x%'"))
                .isInstanceOf(UnsupportedRule.class)
                .hasMessageContaining("LIKE");
        // 整数相除在各数据库中结果不同，不能静默改写。
        assertThatThrownBy(() -> condition("a / b > 1")).isInstanceOf(UnsupportedRule.class);
        assertThatThrownBy(() -> condition("a IN (SELECT x FROM t)"))
                .isInstanceOf(UnsupportedRule.class);
        assertThatThrownBy(() -> condition("a = 'x\\y'")).isInstanceOf(UnsupportedRule.class);
    }

    @Test
    void refusesColumnsWhoseTableIsUnclear() {
        String join = "orders o JOIN shops s ON o.shop_id = s.id";
        assertThatThrownBy(() -> write("CASE WHEN kind = 1 THEN 'x' END", join))
                .isInstanceOf(UnsupportedRule.class)
                .hasMessageContaining("kind");
        assertThatThrownBy(() ->
                        write(
                                "CASE WHEN b.kind = 1 THEN 'x' END",
                                "orders a JOIN orders b ON a.pid = b.id"))
                .isInstanceOf(UnsupportedRule.class);
        assertThatThrownBy(() ->
                        write("CASE WHEN q.kind = 1 THEN 'x' END", "(SELECT kind FROM orders) q"))
                .isInstanceOf(UnsupportedRule.class);
        // CTE 与物理表同名时，列来自 CTE。
        var cte =
                QueryRuleExtractor.extractUnchecked(
                        "WITH orders AS (SELECT 1 AS kind) SELECT CASE WHEN kind = 1 THEN 'x' END"
                                + " AS tier FROM orders");
        assertThatThrownBy(() -> CaseExpressionWriter.write(cte, "tier", (t, c) -> c))
                .isInstanceOf(UnsupportedRule.class);
    }
}

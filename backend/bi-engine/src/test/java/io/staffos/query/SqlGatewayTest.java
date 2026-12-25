package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.gateway.SqlGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SqlGatewayTest {
    private static final QueryFixture F = QueryFixture.shared();

    @Test
    void rewritesTablesIntoPermittedViews() {
        String sql =
                F.gateway.rewrite(
                        "select r.area, sum(f.order_cnt) from fct_trade_di f join dim_region r on"
                                + " f.region_code = r.region_code group by r.area",
                        "warehouse",
                        DemoModel.analyst("e", "华东"));
        assertThat(sql)
                .contains("\"area\" IN ('华东')")
                .contains("AS \"f\"")
                .doesNotContainIgnoringCase("top_buyer_phone");
    }

    @Test
    void runsWithRowPoliciesAndMarksResultsUnverified() {
        SqlGateway.GatewayResult r =
                F.gateway.execute(
                        "SELECT r.area AS area, COUNT(*) AS n FROM fct_trade_di f JOIN dim_region r"
                                + " ON f.region_code = r.region_code GROUP BY r.area",
                        "warehouse",
                        DemoModel.analyst("e", "华东"));
        assertThat(r.rows()).extracting(x -> x.get("area")).containsExactly("华东");
        assertThat(r.lineage().unverified()).isTrue();
        assertThat(r.warnings()).anyMatch(w -> w.contains("未经语义校验"));
    }

    @Test
    void subqueriesAndCtesAreRewrittenToo() {
        SqlGateway.GatewayResult r =
                F.gateway.execute(
                        "WITH t AS (SELECT region_code, SUM(order_cnt) AS n FROM fct_trade_di GROUP"
                                + " BY region_code) SELECT region_code FROM t WHERE region_code IN"
                                + " (SELECT region_code FROM dim_region)",
                        "warehouse",
                        DemoModel.analyst("s", "华南"));
        assertThat(r.rows())
                .extracting(x -> x.get("region_code"))
                .containsExactlyInAnyOrder("GD", "FJ");
    }

    @Test
    void sensitiveColumnsAreDenied() {
        assertThatThrownBy(() ->
                        F.gateway.rewrite(
                                "SELECT top_buyer_phone FROM fct_trade_di",
                                "warehouse",
                                DemoModel.analyst("e", "华东")))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
        assertThatThrownBy(() ->
                        F.gateway.rewrite(
                                "SELECT pay_amount FROM fct_trade_di",
                                "warehouse",
                                DemoModel.guest("g")))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    }

    @Test
    void hiddenAndUnregisteredTablesAreDenied() {
        assertThatThrownBy(() ->
                        F.gateway.rewrite(
                                "SELECT * FROM fct_inventory_di",
                                "warehouse",
                                DemoModel.analyst("e", "华东")))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
        assertThatThrownBy(() ->
                        F.gateway.rewrite(
                                "SELECT * FROM information_schema.tables",
                                "warehouse",
                                DemoModel.admin("root")))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "DELETE FROM fct_trade_di",
                "DROP TABLE dim_region",
                "SELECT 1; SELECT 2",
                "INSERT INTO dim_region VALUES ('X', 'x', 'x')",
                "SELECT FILE_READ('/etc/passwd') FROM dim_region",
                "SELECT * FROM dim_region WHERE",
            })
    void unsafeStatementsAreRejected(String sql) {
        assertThatThrownBy(() -> F.gateway.rewrite(sql, "warehouse", DemoModel.admin("root")))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.UNSAFE_SQL));
    }

    private static String rewriteFor(String dialect, String sql) {
        return new SqlGateway(
                        new io.staffos.semantic.service.InMemorySemanticRepository(
                                CompilerSnapshotTest.withDialect(F.semantics.current(), dialect)),
                        F.permissions,
                        null,
                        null,
                        null)
                .rewrite(sql, "warehouse", DemoModel.analyst("e", "华东"))
                .replaceAll("\\s+", " ");
    }

    @ParameterizedTest
    @ValueSource(strings = {"mysql", "starrocks", "clickhouse"})
    void aBackslashCannotEndATextEarly(String dialect) {
        // Read as an escape, the backslash would hide the quote and run the second text as SQL.
        String sql =
                rewriteFor(
                        dialect,
                        "SELECT area FROM dim_region WHERE area = 'a\\' AND area = ' OR 1=1 -- '");
        assertThat(sql).contains("= 'a\\\\' AND").contains("`area` IN ('华东')");
    }

    @Test
    void sqlServerKeepsTheLimitAndUnicodeText() {
        String sql =
                rewriteFor("sqlserver", "SELECT area FROM dim_region ORDER BY area DESC LIMIT 5");
        assertThat(sql)
                .contains("[area] IN (N'华东')")
                .endsWith("ORDER BY [area] DESC OFFSET 0 ROWS FETCH NEXT 5 ROWS ONLY");
        assertThatThrownBy(() -> rewriteFor("sqlserver", "SELECT area FROM dim_region LIMIT 5"))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.UNSAFE_SQL));
    }

    @Test
    void oracleGetsUpperCaseNamesAndPlainText() {
        String sql =
                rewriteFor(
                        "oracle",
                        "SELECT d.area FROM dim_region AS d ORDER BY d.area DESC LIMIT 5");
        assertThat(sql)
                .contains("\"AREA\" IN ('华东')", "FROM \"DIM_REGION\"")
                .doesNotContain(" AS \"D\"", "u&", "U&")
                .endsWith("ORDER BY \"D\".\"AREA\" DESC FETCH NEXT 5 ROWS ONLY");
    }

    @Test
    void nestedCteCannotShadowOuterPhysicalTableOrBypassPermissions() {
        var east = DemoModel.analyst("e", "华东");
        assertThatThrownBy(() ->
                        F.gateway.rewrite(
                                "SELECT * FROM (WITH secret_tbl AS (SELECT 1 AS x) SELECT * FROM"
                                        + " secret_tbl) a JOIN secret_tbl b ON 1 = 1",
                                "warehouse",
                                east))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));

        String rewritten =
                F.gateway
                        .rewrite(
                                "SELECT b.area FROM (WITH dim_region AS (SELECT 1 AS x) SELECT *"
                                        + " FROM dim_region) a JOIN dim_region b ON 1 = 1",
                                "warehouse",
                                east)
                        .replaceAll("\\s+", " ");
        assertThat(rewritten).contains("\"area\" IN ('华东')");
    }

    @Test
    void orderByAndGroupBySubqueriesAreRewrittenAndChecked() {
        var east = DemoModel.analyst("e", "华东");
        assertThatThrownBy(() ->
                        F.gateway.rewrite(
                                "SELECT area FROM dim_region"
                                        + " ORDER BY (SELECT COUNT(*) FROM unregistered_secret)",
                                "warehouse",
                                east))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));

        assertThatThrownBy(() ->
                        F.gateway.rewrite(
                                "SELECT area FROM dim_region GROUP BY area, (SELECT COUNT(*) FROM"
                                        + " unregistered_secret)",
                                "warehouse",
                                east))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    }
}

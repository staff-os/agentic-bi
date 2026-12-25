package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SystemCatalogTest {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "String|String|false",
                "Nullable(Decimal(18, 2))|Decimal(18, 2)|true",
                "LowCardinality(Nullable(String))|String|true",
                "LowCardinality(String)|String|false",
                "SimpleAggregateFunction(sum, Nullable(UInt64))|UInt64|true",
                "SimpleAggregateFunction(max, DateTime64(3, 'UTC'))|DateTime64|false",
                "DateTime('Asia/Shanghai')|DateTime|false",
                "Enum8('a(' = 1, 'b' = 2)|Enum8|false",
                "Array(Nullable(String))|Array|false",
                "FixedString(16)|FixedString|false"
            })
    void clickHouseTypesLoseTheirStorageWrappers(String raw, String type, boolean nullable) {
        assertThat(SystemCatalog.clickHouseType(raw)).isEqualTo(type);
        assertThat(SystemCatalog.clickHouseNullable(raw)).isEqualTo(nullable);
    }

    @Test
    void sqlServerRowVersionsAreNotTimes() {
        assertThat(SystemCatalog.sqlServerType("timestamp")).isEqualTo("rowversion");
        assertThat(SystemCatalog.sqlServerType("int identity")).isEqualTo("int");
        assertThat(SystemCatalog.sqlServerType("DATETIME2")).isEqualTo("datetime2");
    }

    @Test
    void onlySqlServerPoolsCheckTheDefaultSchema() {
        ConnectionSettings s =
                new ConnectionSettings("h", null, "db", "mart", "u", null, null, null, Map.of());
        assertThat(SessionCheck.initSql(DataSourceType.SQLSERVER, s))
                .startsWith("IF ISNULL(SCHEMA_NAME(), N'') <> N'mart' RAISERROR(N'")
                .contains("DEFAULT_SCHEMA = mart");
        assertThat(SessionCheck.initSql(DataSourceType.CLICKHOUSE, s)).isNull();
        assertThat(SessionCheck.initSql(DataSourceType.POSTGRESQL, s)).isNull();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "NUMBER|NUMBER",
                "VARCHAR2|VARCHAR2",
                "TIMESTAMP(6)|TIMESTAMP",
                "TIMESTAMP(6) WITH TIME ZONE|TIMESTAMP WITH TIME ZONE",
                "INTERVAL DAY(2) TO SECOND(6)|INTERVAL DAY TO SECOND"
            })
    void oracleTypesLoseTheirLengths(String raw, String type) {
        assertThat(SystemCatalog.oracleType(raw)).isEqualTo(type);
    }

    @Test
    void oraclePoolsReadTheChosenSchema() {
        ConnectionSettings s =
                new ConnectionSettings("h", null, "db", "MART", "u", null, null, null, Map.of());
        assertThat(SessionCheck.initSql(DataSourceType.ORACLE, s))
                .isEqualTo("ALTER SESSION SET CURRENT_SCHEMA = \"MART\"");
    }
}

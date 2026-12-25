package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.ConnectionSettings.SslMode;
import io.staffos.datasource.DataSourceType;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JdbcUrlsTest {

    static ConnectionSettings settings(String host, String db, Map<String, String> params) {
        return new ConnectionSettings(host, null, db, null, "reader", null, null, null, params);
    }

    @Test
    void mysqlUrlForcesDangerousOptionsOff() {
        var s =
                settings("db.example.com", "sales", Map.of("serverTimezone", "Asia/Shanghai"))
                        .withDefaults(DataSourceType.MYSQL);
        JdbcUrls.validate(DataSourceType.MYSQL, s);
        String url = JdbcUrls.url(DataSourceType.MYSQL, s);
        assertThat(url)
                .startsWith("jdbc:mysql://db.example.com:3306/sales?")
                .contains("serverTimezone=Asia%2FShanghai")
                .contains("sslMode=PREFERRED")
                .contains("connectTimeout=10000")
                .contains("socketTimeout=135000")
                .contains("allowLoadLocalInfile=false")
                .contains("allowUrlInLocalInfile=false")
                .contains("autoDeserialize=false")
                .contains("allowMultiQueries=false");
    }

    @Test
    void starrocksUsesTheMysqlProtocolOnItsOwnPort() {
        var s = settings("sr.internal", "dw", Map.of()).withDefaults(DataSourceType.STARROCKS);
        assertThat(JdbcUrls.url(DataSourceType.STARROCKS, s))
                .startsWith("jdbc:mysql://sr.internal:9030/dw?");
    }

    @Test
    void postgresUrlIsReadOnlyWithSchemaAndSsl() {
        var s =
                new ConnectionSettings(
                                "10.0.0.5",
                                6432,
                                "analytics",
                                "mart",
                                "reader",
                                SslMode.REQUIRED,
                                5,
                                4,
                                Map.of())
                        .withDefaults(DataSourceType.POSTGRESQL);
        JdbcUrls.validate(DataSourceType.POSTGRESQL, s);
        assertThat(JdbcUrls.url(DataSourceType.POSTGRESQL, s))
                .startsWith("jdbc:postgresql://10.0.0.5:6432/analytics?")
                .contains("sslmode=require")
                .contains("readOnly=true")
                .contains("currentSchema=mart")
                .contains("connectTimeout=5")
                .contains("ApplicationName=bi-platform");
        assertThat(s.address(DataSourceType.POSTGRESQL))
                .isEqualTo("10.0.0.5:6432/analytics · mart");
    }

    @Test
    void postgresDefaultsToPublicSchema() {
        var s = settings("pg", "db", Map.of()).withDefaults(DataSourceType.POSTGRESQL);
        assertThat(s.schema()).isEqualTo("public");
        assertThat(s.port()).isEqualTo(5432);
    }

    @Test
    void h2OnlyOpensExistingInMemoryDatabases() {
        var s = settings(null, "warehouse", Map.of()).withDefaults(DataSourceType.H2);
        JdbcUrls.validate(DataSourceType.H2, s);
        assertThat(JdbcUrls.url(DataSourceType.H2, s))
                .isEqualTo("jdbc:h2:mem:warehouse;IFEXISTS=TRUE");
        assertThat(s.address(DataSourceType.H2)).isEqualTo("mem:warehouse");
    }

    @Test
    void refusesMalformedParts() {
        assertField(settings("db;host", "x", Map.of()), DataSourceType.MYSQL, "host");
        assertField(
                settings("db.example.com", "sales;INIT=RUNSCRIPT", Map.of()),
                DataSourceType.MYSQL,
                "database");
        assertField(settings("db.example.com", null, Map.of()), DataSourceType.MYSQL, "database");
        assertField(
                new ConnectionSettings("h", 70_000, "d", null, "u", null, null, null, Map.of()),
                DataSourceType.MYSQL,
                "port");
        assertField(
                new ConnectionSettings(
                        "h", null, "d", "bad schema", "u", null, null, null, Map.of()),
                DataSourceType.POSTGRESQL,
                "schema");
        assertField(
                new ConnectionSettings("h", null, "d", null, " ", null, null, null, Map.of()),
                DataSourceType.MYSQL,
                "username");
        assertField(
                new ConnectionSettings(
                        "h", null, "d", null, "u\u0000x", null, null, null, Map.of()),
                DataSourceType.MYSQL,
                "username");
        assertField(
                new ConnectionSettings("h", null, "d", null, "u", null, 0, null, Map.of()),
                DataSourceType.MYSQL,
                "connectTimeoutSeconds");
        assertField(
                new ConnectionSettings("h", null, "d", null, "u", null, null, 99, Map.of()),
                DataSourceType.MYSQL,
                "maxPoolSize");
    }

    @Test
    void refusesParametersOutsideTheAllowList() {
        assertField(
                settings("h", "d", Map.of("allowLoadLocalInfile", "true")),
                DataSourceType.MYSQL,
                "params");
        assertField(
                settings("h", "d", Map.of("socketFactory", "x")),
                DataSourceType.POSTGRESQL,
                "params");
        assertField(
                settings("h", "d", Map.of("characterEncoding", "utf8&autoDeserialize=true")),
                DataSourceType.MYSQL,
                "params");
    }

    @Test
    void typesWithoutAConnectorCannotBuildUrls() {
        assertThatThrownBy(() -> JdbcUrls.url(DataSourceType.HIVE, settings("h", "d", Map.of())))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("暂不支持");
    }

    @Test
    void sameTargetIgnoresPoolAndTimeoutChanges() {
        var a = new ConnectionSettings("h", 1, "d", null, "u", null, 10, 8, Map.of());
        var b = new ConnectionSettings("h", 1, "d", null, "u", SslMode.REQUIRED, 30, 2, Map.of());
        var c = new ConnectionSettings("h2", 1, "d", null, "u", null, 10, 8, Map.of());
        assertThat(a.sameTarget(b)).isTrue();
        assertThat(a.sameTarget(c)).isFalse();
    }

    private static void assertField(ConnectionSettings s, DataSourceType type, String field) {
        assertThatThrownBy(() -> JdbcUrls.validate(type, s.withDefaults(type)))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.details()).containsEntry("field", field));
    }

    @Test
    void sqlServerUrlNamesTheDatabaseAndEncryptsByDefault() {
        var s = settings("ms.internal", "sales", Map.of()).withDefaults(DataSourceType.SQLSERVER);
        JdbcUrls.validate(DataSourceType.SQLSERVER, s);
        assertThat(s.schema()).isEqualTo("dbo");
        assertThat(s.address(DataSourceType.SQLSERVER)).isEqualTo("ms.internal:1433/sales · dbo");
        assertThat(JdbcUrls.url(DataSourceType.SQLSERVER, s))
                .isEqualTo(
                        "jdbc:sqlserver://ms.internal:1433;applicationName=bi-platform;databaseName=sales;"
                            + "encrypt=true;trustServerCertificate=true;loginTimeout=10;socketTimeout=135000");
    }

    @Test
    void clickHouseUrlFixesTheSettingsQueriesRelyOn() {
        var s =
                new ConnectionSettings(
                                "ch.internal",
                                8443,
                                "mart",
                                null,
                                "reader",
                                SslMode.REQUIRED,
                                5,
                                4,
                                Map.of())
                        .withDefaults(DataSourceType.CLICKHOUSE);
        JdbcUrls.validate(DataSourceType.CLICKHOUSE, s);
        assertThat(JdbcUrls.url(DataSourceType.CLICKHOUSE, s))
                .startsWith("jdbc:clickhouse://ch.internal:8443/mart?")
                .contains("ssl=true", "ssl_mode=TRUST", "connection_timeout=5000")
                .contains("clickhouse_setting_join_use_nulls=1", "clickhouse_setting_readonly=2");
        var plain =
                settings("ch.internal", "mart", Map.of()).withDefaults(DataSourceType.CLICKHOUSE);
        assertThat(JdbcUrls.url(DataSourceType.CLICKHOUSE, plain))
                .startsWith("jdbc:clickhouse://ch.internal:8123/mart?")
                .contains("ssl=false");
    }

    @Test
    void newTypesRefuseOptionsThatChangeWhoOrWhatIsTrusted() {
        for (String param :
                java.util.List.of(
                        "trustServerCertificate", "authentication", "socketFactoryClass")) {
            assertInvalid(DataSourceType.SQLSERVER, null, Map.of(param, "x"), "params");
        }
        assertInvalid(
                DataSourceType.CLICKHOUSE,
                null,
                Map.of("clickhouse_setting_readonly", "0"),
                "params");
        assertInvalid(DataSourceType.SQLSERVER, SslMode.PREFERRED, Map.of(), "sslMode");
        assertInvalid(DataSourceType.CLICKHOUSE, SslMode.PREFERRED, Map.of(), "sslMode");
    }

    private static void assertInvalid(
            DataSourceType type, SslMode ssl, Map<String, String> params, String field) {
        var s =
                new ConnectionSettings("h", null, "db", null, "u", ssl, null, null, params)
                        .withDefaults(type);
        assertThatThrownBy(() -> JdbcUrls.validate(type, s))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.details()).containsEntry("field", field));
    }

    @Test
    void oracleReadsTheAccountsOwnSchemaUnlessToldOtherwise() {
        var s = settings("ora.internal", "pdb1.example.com", Map.of());
        var own = s.withDefaults(DataSourceType.ORACLE);
        JdbcUrls.validate(DataSourceType.ORACLE, own);
        assertThat(own.schema()).isEqualTo("READER");
        assertThat(own.address(DataSourceType.ORACLE))
                .isEqualTo("ora.internal:1521/pdb1.example.com · READER");
        assertThat(JdbcUrls.url(DataSourceType.ORACLE, own))
                .isEqualTo("jdbc:oracle:thin:@//ora.internal:1521/pdb1.example.com");
        var mart =
                new ConnectionSettings(
                                "h",
                                null,
                                "pdb",
                                "mart",
                                "reader",
                                SslMode.REQUIRED,
                                5,
                                4,
                                Map.of())
                        .withDefaults(DataSourceType.ORACLE);
        assertThat(mart.schema()).isEqualTo("MART");
        assertThat(JdbcUrls.properties(DataSourceType.ORACLE, mart, "pw"))
                .containsEntry("user", "reader")
                .containsEntry("password", "pw")
                .containsEntry("oracle.net.encryption_client", "REQUIRED")
                .containsEntry("oracle.net.CONNECT_TIMEOUT", "5000")
                .containsEntry("oracle.jdbc.J2EE13Compliant", "true");
        assertThat(JdbcUrls.properties(DataSourceType.MYSQL, mart, null)).hasSize(2);
        assertInvalid(
                DataSourceType.ORACLE, null, Map.of("oracle.net.wallet_location", "x"), "params");
        assertField(settings("h", "pdb?TNS_ADMIN=x", Map.of()), DataSourceType.ORACLE, "database");
        assertField(settings("h", "pdb/x", Map.of()), DataSourceType.ORACLE, "database");
    }
}

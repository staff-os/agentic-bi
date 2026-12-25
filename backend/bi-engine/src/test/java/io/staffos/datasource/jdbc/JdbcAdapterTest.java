package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JdbcAdapterTest {
    private static final ConnectionSettings SETTINGS =
            new ConnectionSettings(
                    "db", null, "warehouse", "APP", "reader", null, null, null, Map.of());

    @ParameterizedTest
    @EnumSource(
            value = DataSourceType.class,
            names = {"MYSQL", "STARROCKS", "DORIS"})
    void mysqlFamilyUsesDatabaseAndOwnPort(DataSourceType type) {
        var adapter = JdbcAdapter.of(type);
        assertThat(adapter).isSameAs(JdbcAdapter.of(DataSourceType.MYSQL));
        assertThat(adapter.catalog()).isSameAs(DriverCatalog.DATABASE);
        assertThat(DriverCatalog.DATABASE.scope(SETTINGS))
                .isEqualTo(new DriverCatalog.Scope("warehouse", null));
        assertThat(adapter.url(SETTINGS.withDefaults(type)))
                .startsWith(
                        "jdbc:mysql://db:"
                                + (type == DataSourceType.MYSQL ? 3306 : 9030)
                                + "/warehouse?");
    }

    @Test
    void fileMetadataDoesNotEnableDirectConnections() throws SQLException {
        for (var type : DataSourceType.values()) {
            if (type.protocol() == DataSourceType.Protocol.NONE) {
                assertThatThrownBy(() -> JdbcUrls.url(type, SETTINGS))
                        .isInstanceOf(BiException.class);
            }
        }
        try (var c = DriverManager.getConnection("jdbc:h2:mem:p4_file");
                var st = c.createStatement()) {
            st.execute("CREATE SCHEMA APP");
            st.execute("CREATE TABLE APP.SALES (ID INT PRIMARY KEY)");
            st.execute("CREATE TABLE PUBLIC.SALES (OTHER_ID INT)");
            var snapshot = MetadataReader.read(c, DataSourceType.FILE, SETTINGS, 10);
            assertThat(snapshot.tables())
                    .extracting(TableMeta::qualifiedName)
                    .containsExactly("APP.SALES");
            assertThat(snapshot.tables().getFirst().columns().getFirst().name()).isEqualTo("ID");
        }
    }

    @Test
    void schemaCheckIsBoundToTheSqlServerAdapter() throws SQLException {
        var session = JdbcAdapter.of(DataSourceType.SQLSERVER).session();
        try (var c = DriverManager.getConnection("jdbc:h2:mem:p4_session");
                var st = c.createStatement()) {
            assertThatThrownBy(() -> session.verify(c, SETTINGS))
                    .isInstanceOfSatisfying(
                            SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"))
                    .hasMessageContaining("DEFAULT_SCHEMA = APP")
                    .hasMessageNotContaining("reader");
            SessionCheck.STANDARD.verify(c, SETTINGS);
            st.execute("CREATE SCHEMA APP");
            c.setSchema("APP");
            session.verify(c, SETTINGS);
            assertThat(session.initSql(SETTINGS)).contains("SCHEMA_NAME()", "DEFAULT_SCHEMA = APP");
        }
    }

    @Test
    void driverCatalogRechecksSchemaColumnsAndCompositeKeys() throws SQLException {
        try (var c = DriverManager.getConnection("jdbc:h2:mem:p4_keys");
                var st = c.createStatement()) {
            st.execute("CREATE SCHEMA APP");
            st.execute("SET SCHEMA APP");
            st.execute("CREATE TABLE DIM_SHOP (TENANT INT, ID INT, PRIMARY KEY(TENANT, ID))");
            st.execute("CREATE TABLE PUBLIC.DIM_SHOP (ID INT PRIMARY KEY)");
            st.execute(
                    "CREATE TABLE FCT_LINE (ID INT PRIMARY KEY, ORG INT, SHOP INT, OTHER_ID INT,"
                            + " FOREIGN KEY(ORG,SHOP) REFERENCES DIM_SHOP(TENANT,ID), FOREIGN"
                            + " KEY(OTHER_ID) REFERENCES PUBLIC.DIM_SHOP(ID))");
            st.execute("CREATE TABLE FCTXLINE (OTHER_COL INT)");
            st.execute("CREATE VIEW V_SALES AS SELECT ID FROM FCT_LINE");
            var type = DataSourceType.H2;
            assertThat(MetadataReader.read(c, type, SETTINGS, 1).truncated()).isTrue();
            var all = MetadataReader.read(c, type, SETTINGS, 4);
            assertThat(all.truncated()).isFalse();
            assertThat(all.tables())
                    .extracting(TableMeta::name)
                    .containsExactly("DIM_SHOP", "FCTXLINE", "FCT_LINE", "V_SALES");
            assertThat(all.tables().getLast().type()).isEqualTo("VIEW");
            var parent = all.tables().getFirst();
            assertThat(KeyMetadata.read(c, type, parent).primary()).containsExactly("TENANT", "ID");
            var table = all.tables().get(2);
            var keys = KeyMetadata.read(c, type, table);
            assertThat(keys.current()).isTrue();
            assertThat(keys.foreign()).hasSize(2);
            assertThat(keys.foreign())
                    .anySatisfy(f -> {
                        assertThat(f.table()).isEqualTo("DIM_SHOP");
                        assertThat(f.keys())
                                .containsExactly(
                                        new KeyMetadata.Pair("ORG", "TENANT"),
                                        new KeyMetadata.Pair("SHOP", "ID"));
                    });
            assertThat(keys.foreign()).anySatisfy(f -> assertThat(f.table()).isEmpty());
            c.setSchema("PUBLIC");
            assertThat(KeyMetadata.read(c, type, table)).isEqualTo(KeyMetadata.unknown());
            c.setSchema("APP");
            st.execute("ALTER TABLE FCT_LINE ADD COLUMN QTY INT");
            assertThat(KeyMetadata.read(c, type, table)).isEqualTo(KeyMetadata.unknown());
        }
    }

    @Test
    void oracleUsesTheConfiguredSchemaForBothSessionAndCatalog() {
        var adapter = JdbcAdapter.of(DataSourceType.ORACLE);
        assertThat(adapter.session().initSql(SETTINGS))
                .isEqualTo("ALTER SESSION SET CURRENT_SCHEMA = \"APP\"");
        assertThat(adapter.catalog()).isSameAs(SystemCatalog.ORACLE);
        assertThat(SystemCatalog.ORACLE.namespace(SETTINGS)).isEqualTo("APP");
        assertThat(adapter.catalog().typeName("TIMESTAMP(6) WITH TIME ZONE"))
                .isEqualTo("TIMESTAMP WITH TIME ZONE");
    }

    @Test
    void queryResultsUseTheSameTypeRulesAsCatalogRows() {
        assertThat(
                        JdbcAdapter.of(DataSourceType.CLICKHOUSE)
                                .catalog()
                                .typeName("LowCardinality(Nullable(String))"))
                .isEqualTo("String");
        assertThat(JdbcAdapter.of(DataSourceType.SQLSERVER).catalog().typeName("timestamp"))
                .isEqualTo("rowversion");
        assertThat(JdbcAdapter.of(DataSourceType.POSTGRESQL).catalog().typeName("timestamp"))
                .isEqualTo("timestamp");
    }
}

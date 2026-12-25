package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 升级到 V23 时，已发布的看板补一条历史，未发布的不补。PostgresIntegrationTest 复用同一检查。 */
public class DashboardVersionMigrationTest {

    @Test
    void upgradeKeepsWhatIsPublishedNow() {
        verify(
                new DriverManagerDataSource(
                        "jdbc:h2:mem:"
                                + UUID.randomUUID()
                                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
                        "sa",
                        ""),
                "public");
    }

    /** 在指定 schema 中从 V22 升级到最新，并核对补出的历史和级联删除。 */
    public static void verify(DataSource db, String schema) {
        flyway(db, schema, "22").migrate();
        JdbcClient jdbc = JdbcClient.create(db);
        String table = schema + ".dashboard";
        String content = "{\"title\":\"线上\",\"widgets\":[]}";
        insert(jdbc, table, "db_live", content, 4, "'bob'", "TIMESTAMP '2026-12-01 08:00:00'");
        insert(jdbc, table, "db_draft", null, 0, "NULL", "NULL");

        flyway(db, schema, "latest").migrate();

        List<Map<String, Object>> rows =
                jdbc.sql(
                                "SELECT dashboard_id, version_no, content, published_by FROM "
                                        + table
                                        + "_version WHERE published_at IS NOT NULL")
                        .query()
                        .listOfRows();
        assertThat(rows)
                .singleElement()
                .satisfies(row -> {
                    assertThat(row)
                            .containsEntry("dashboard_id", "db_live")
                            .containsEntry("version_no", 4);
                    assertThat(row.get("published_by")).isEqualTo("bob");
                });
        assertThat(
                        jdbc.sql("SELECT content FROM " + table + "_version")
                                .query(String.class)
                                .single())
                .isEqualTo(content);
        jdbc.sql("DELETE FROM " + table + " WHERE id = 'db_live'").update();
        assertThat(
                        jdbc.sql("SELECT COUNT(*) FROM " + table + "_version")
                                .query(Integer.class)
                                .single())
                .isZero();
    }

    private static Flyway flyway(DataSource db, String schema, String target) {
        return Flyway.configure()
                .dataSource(db)
                .schemas(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private static void insert(
            JdbcClient jdbc,
            String table,
            String id,
            @org.jspecify.annotations.Nullable String published,
            int version,
            String by,
            String at) {
        jdbc.sql(
                        "INSERT INTO "
                                + table
                                + " (id, tenant, owner, title, visibility, draft, published,"
                                + " published_version, published_at, published_by, status,"
                                + " created_at, updated_by, updated_at, version) VALUES (?, 't1',"
                                + " 'alice', '草稿', 'TENANT', '{}', ?, ?, "
                                + at
                                + ", "
                                + by
                                + ", 'CHANGED', CURRENT_TIMESTAMP, 'alice', CURRENT_TIMESTAMP, 7)")
                .params(id, published, version)
                .update();
    }
}

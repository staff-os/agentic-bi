package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class GoalMigrationTest {
    @Test
    void upgradesFromFiftyFourAndProtectsTenantKeys() {
        var db =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:"
                                + UUID.randomUUID()
                                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        Flyway.configure().dataSource(db).target("54").load().migrate();
        Flyway.configure().dataSource(db).target("55").load().migrate();
        var jdbc = JdbcClient.create(db);
        String plan =
                "INSERT INTO"
                    + " goal_plan(tenant,plan_id,scenario,month_start,metric_key,org_system,business_zone,currency,lock_rev,head_event)"
                    + " VALUES(?,?,'OPERATING',DATE"
                    + " '2026-08-01','gmv','area','Asia/Shanghai','CNY',1,0)";
        jdbc.sql(plan).params("a", "p").update();
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V55__monthly_goals.sql"))
                .execute(db);
        String grant =
                "INSERT INTO"
                    + " goal_grant(tenant,plan_id,principal_type,principal_id,org_id,permission,rev)"
                    + " VALUES('b','p','USER','u','*','MANAGE',1)";
        assertThatThrownBy(() -> jdbc.sql(grant).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql(plan).params("a", "other").update())
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.sql(plan).params("b", "p").update();
        jdbc.sql(grant).update();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM goal_plan").query(Integer.class).single())
                .isEqualTo(2);
        var size =
                jdbc.sql(
                                "SELECT numeric_precision,numeric_scale FROM"
                                    + " information_schema.columns WHERE table_name='goal_line' AND"
                                    + " column_name='amount'")
                        .query((rs, n) -> rs.getInt(1) + ":" + rs.getInt(2))
                        .single();
        assertThat(size).isEqualTo("24:2");
    }
}

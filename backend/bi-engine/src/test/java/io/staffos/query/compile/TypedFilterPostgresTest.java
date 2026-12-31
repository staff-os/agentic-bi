package io.staffos.query.compile;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** H2 会自动转换文本，只有真实 PostgreSQL 能发现类型不符。需要 Docker。 */
@Tag("docker")
@Testcontainers(disabledWithoutDocker = true)
class TypedFilterPostgresTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void filtersABooleanColumn() {
        var jdbc =
                new JdbcTemplate(
                        new DriverManagerDataSource(
                                POSTGRES.getJdbcUrl(),
                                POSTGRES.getUsername(),
                                POSTGRES.getPassword()));
        jdbc.execute("CREATE TABLE orders (id INT, is_deleted BOOLEAN)");
        jdbc.execute("INSERT INTO orders VALUES (1, FALSE), (2, TRUE), (3, FALSE)");
        var gone = TypedFilterTest.field("is_deleted", "boolean");
        for (String op : List.of("eq", "in")) {
            Sql where =
                    Predicates.predicate(
                            gone.expr(),
                            op,
                            Predicates.typed(List.of("false"), gone),
                            Dialect.POSTGRES);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM orders t WHERE " + where.text(),
                                    Integer.class,
                                    where.params().toArray()))
                    .isEqualTo(2);
        }
    }
}

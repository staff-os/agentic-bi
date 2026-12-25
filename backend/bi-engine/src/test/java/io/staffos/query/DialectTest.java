package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.query.compile.Dialect;
import org.junit.jupiter.api.Test;

class DialectTest {

    @Test
    void mysqlTruncatesDatesWithoutDateTrunc() {
        Dialect d = Dialect.of("mysql");
        assertThat(d.bucket("f.dt", "day")).isEqualTo("f.dt");
        assertThat(d.bucket("f.dt", "week"))
                .isEqualTo("DATE(DATE_SUB(f.dt, INTERVAL WEEKDAY(f.dt) DAY))");
        assertThat(d.bucket("f.dt", "month")).isEqualTo("DATE(DATE_FORMAT(f.dt, '%Y-%m-01'))");
        assertThat(d.bucket("f.dt", "quarter")).contains("QUARTER(f.dt)");
        assertThat(d.bucket("f.dt", "year")).isEqualTo("MAKEDATE(YEAR(f.dt), 1)");
        assertThat(d.doubleType()).startsWith("DECIMAL");
        assertThatThrownBy(() -> d.bucket("f.dt", "hour"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void otherDialectsUseDateTrunc() {
        assertThat(Dialect.of("h2").bucket("x", "week"))
                .isEqualTo("CAST(DATE_TRUNC('iso_week', x) AS DATE)");
        assertThat(Dialect.of("h2").bucket("x", "month"))
                .isEqualTo("CAST(DATE_TRUNC('month', x) AS DATE)");
        assertThat(Dialect.of("postgresql").bucket("x", "week"))
                .isEqualTo("CAST(DATE_TRUNC('week', x) AS DATE)");
        assertThat(Dialect.of("postgresql").bucket("x", "month"))
                .isEqualTo("CAST(DATE_TRUNC('month', x) AS DATE)");
        assertThat(Dialect.of("starrocks").bucket("x", "week"))
                .isEqualTo("CAST(DATE_TRUNC('week', x) AS DATE)");
        assertThat(Dialect.of("doris")).isEqualTo(Dialect.STARROCKS);
        assertThatThrownBy(() -> Dialect.of("hive")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sqlServerHasNoLimitAndNeedsWiderSums() {
        Dialect d = Dialect.of("sqlserver");
        assertThat(d.bucket("x", "week"))
                .isEqualTo("DATEADD(DAY, -(DATEDIFF(DAY, '19000101', x) % 7), CAST(x AS DATE))");
        assertThat(d.bucket("x", "month")).isEqualTo("DATEFROMPARTS(YEAR(x), MONTH(x), 1)");
        assertThat(d.bucket("x", "quarter"))
                .isEqualTo("DATEFROMPARTS(YEAR(x), (DATEPART(QUARTER, x) - 1) * 3 + 1, 1)");
        assertThat(d.bucket("x", "year")).isEqualTo("DATEFROMPARTS(YEAR(x), 1, 1)");
        assertThat(d.day("x")).isEqualTo("CAST(x AS DATE)");
        assertThat(d.doubleType()).isEqualTo("FLOAT");
        assertThatThrownBy(() -> d.bucket("x", "hour"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void clickHouseKeepsNullsWhenItConverts() {
        Dialect d = Dialect.of("clickhouse");
        assertThat(d.bucket("x", "week")).isEqualTo("toMonday(x)");
        assertThat(d.bucket("x", "month")).isEqualTo("toStartOfMonth(x)");
        assertThat(d.bucket("x", "quarter")).isEqualTo("toStartOfQuarter(x)");
        assertThat(d.bucket("x", "year")).isEqualTo("toStartOfYear(x)");
        assertThat(d.day("x")).isEqualTo("toDate(x)");
        assertThat(d.doubleType()).isEqualTo("Nullable(Float64)");
        assertThatThrownBy(() -> d.bucket("x", "hour"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oracleDatesHaveATimeOfDay() {
        Dialect d = Dialect.of("oracle");
        assertThat(d.bucket("x", "day")).isEqualTo("x");
        assertThat(d.bucket("x", "week")).isEqualTo("TRUNC(x, 'IW')");
        assertThat(d.bucket("x", "month")).isEqualTo("TRUNC(x, 'MM')");
        assertThat(d.bucket("x", "quarter")).isEqualTo("TRUNC(x, 'Q')");
        assertThat(d.bucket("x", "year")).isEqualTo("TRUNC(x, 'YYYY')");
        assertThat(d.day("x")).isEqualTo("TRUNC(x)");
        assertThat(d.doubleType()).isEqualTo("NUMBER");
        assertThatThrownBy(() -> d.bucket("x", "hour"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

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
    assertThatThrownBy(() -> d.bucket("f.dt", "hour")).isInstanceOf(IllegalArgumentException.class);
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
    assertThatThrownBy(() -> Dialect.of("oracle")).isInstanceOf(IllegalArgumentException.class);
  }
}

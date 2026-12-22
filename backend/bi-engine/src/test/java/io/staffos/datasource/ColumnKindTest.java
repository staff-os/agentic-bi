package io.staffos.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ColumnKindTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        "CHARACTER VARYING;TEXT",
        "bpchar;TEXT",
        "LowCardinality(Nullable(String));TEXT",
        "int8;INTEGER",
        "Nullable(UInt64);INTEGER",
        "bigserial;INTEGER",
        "NUMERIC(18,2);NUMBER",
        "float8;NUMBER",
        "DATE;DATE",
        "timestamptz;TIMESTAMP",
        "DateTime64(3);TIMESTAMP",
        "bool;BOOLEAN",
        "INTERVAL DAY;OTHER",
        "point;OTHER",
        "uuid;OTHER"
      })
  void namesOfOneKindAreEqual(String type, ColumnKind kind) {
    assertThat(ColumnKind.of(type)).isEqualTo(kind);
  }

  @Test
  void onlyAnotherKindOfValueCountsAsAChange() {
    assertThat(ColumnKind.differs("VARCHAR(8)", "CHARACTER VARYING")).isFalse();
    assertThat(ColumnKind.differs("INT", "BIGINT")).isFalse();
    assertThat(ColumnKind.differs("INT", "VARCHAR")).isTrue();
    assertThat(ColumnKind.differs("DATE", "TIMESTAMP")).isTrue();
    assertThat(ColumnKind.differs("uuid", "json")).isTrue();
    assertThat(ColumnKind.differs("uuid", "UUID")).isFalse();
  }
}

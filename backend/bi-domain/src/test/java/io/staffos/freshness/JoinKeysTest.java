package io.staffos.freshness;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/** Joined tables whose keys stop being unique are found, reported once and cleared. */
class JoinKeysTest {
  private final FreshnessFixture f;

  JoinKeysTest() throws SQLException {
    f = new FreshnessFixture();
    f.joinKeys.tick();
  }

  @Test
  void findsRepeatedKeysTellsOnceAndClears() throws SQLException {
    assertThat(f.service.repeatedJoins("ds_sales")).isEmpty();
    f.sql("INSERT INTO dim VALUES ('e', '华东区')", "INSERT INTO dim VALUES (NULL, 'x'), (NULL, 'y')");
    f.clock.at(FreshnessFixture.ANCHOR, 20, 0);
    f.joinKeys.tick();
    assertThat(f.service.repeatedJoins("ds_sales")).as("checked daily").isEmpty();

    f.clock.at(FreshnessFixture.ANCHOR.plusDays(1), 10, 0);
    f.joinKeys.tick();
    assertThat(f.service.repeatedJoins("ds_sales")).containsExactly("d");
    assertThat(f.notices).containsExactly("ds_sales: 关联表 dim 的 region_code 出现重复值");

    f.clock.at(FreshnessFixture.ANCHOR.plusDays(1), 11, 0);
    f.joinKeys.tick();
    assertThat(f.notices).hasSize(1);

    f.sql("DELETE FROM dim WHERE area = '华东区'");
    f.clock.at(FreshnessFixture.ANCHOR.plusDays(1), 12, 0);
    f.joinKeys.tick();
    assertThat(f.service.repeatedJoins("ds_sales")).as("empty keys never match").isEmpty();
  }

  @Test
  void aFailedCheckKeepsTheLastFinding() throws SQLException {
    f.sql("INSERT INTO dim VALUES ('e', '华东区')");
    f.clock.at(FreshnessFixture.ANCHOR.plusDays(1), 10, 0);
    f.joinKeys.tick();
    f.sql("ALTER TABLE dim RENAME TO gone");
    f.clock.at(FreshnessFixture.ANCHOR.plusDays(1), 11, 0);
    f.joinKeys.tick();
    assertThat(f.service.repeatedJoins("ds_sales")).containsExactly("d");
    JoinKeyState s = f.store.joinKeys("ds_sales").orElseThrow();
    assertThat(s.checkedAt()).isBefore(s.attemptedAt());
  }
}

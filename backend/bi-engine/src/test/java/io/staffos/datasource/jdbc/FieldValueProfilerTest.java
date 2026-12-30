package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.FieldValueProfile;
import io.staffos.datasource.TableMeta;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FieldValueProfilerTest {

    @Test
    void protectionUsesOriginalNameAndExplicitColumnComment() throws Exception {
        try (var conn =
                        DriverManager.getConnection(
                                "jdbc:h2:mem:profile_hints;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                                "sa",
                                "");
                var st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE meta_samples(c1 VARCHAR, district_tel_number VARCHAR, satellite"
                            + " VARCHAR)");
            st.execute("INSERT INTO meta_samples VALUES ('a','b','c')");
            var table =
                    new TableMeta(
                            "public",
                            "meta_samples",
                            "TABLE",
                            null,
                            List.of(
                                    new TableMeta.Column("c1", "VARCHAR", false, false, "应急联系人电话"),
                                    new TableMeta.Column(
                                            "district_tel_number", "VARCHAR", false, false, "备用"),
                                    new TableMeta.Column(
                                            "satellite", "VARCHAR", false, false, "轨道")));
            var profiles =
                    FieldValueProfiler.profileTable(
                            conn, "t1", "warehouse", table, Set.of(), Clock.systemUTC());
            assertThat(profiles)
                    .extracting(FieldValueProfile::protectedColumn)
                    .containsExactly(true, true, false);
            assertThat(profiles.subList(0, 2))
                    .allMatch(p ->
                            p.topValues().isEmpty()
                                    && p.fallbackCodes().isEmpty()
                                    && p.minValue() == null
                                    && p.maxValue() == null);
        }
    }

    @Test
    void profilesLowCardinalityFallbacksAndNeverSamplesProtectedColumns() throws Exception {
        String url =
                "jdbc:h2:mem:fieldValueProfilerTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(url, "sa", "");
                Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE shop_profile_sample ("
                            + "shop_level VARCHAR(32), "
                            + "hotel_name VARCHAR(32), "
                            + "owner_phone VARCHAR(32), "
                            + "secret_tag VARCHAR(32))");
            st.execute(
                    "INSERT INTO shop_profile_sample VALUES "
                            + "('A', '西湖大酒店', '13800001111', 'TOP_SECRET'), "
                            + "('B', '西湖大酒店', '13800002222', 'TOP_SECRET'), "
                            + "('-1', '西湖大酒店', '13800003333', 'INTERNAL'), "
                            + "(NULL, '西湖大酒店', NULL, 'INTERNAL')");

            TableMeta meta =
                    new TableMeta(
                            "public",
                            "shop_profile_sample",
                            "TABLE",
                            "店铺样例",
                            List.of(
                                    new TableMeta.Column(
                                            "shop_level", "VARCHAR", true, false, null),
                                    new TableMeta.Column(
                                            "hotel_name", "VARCHAR", true, false, null),
                                    new TableMeta.Column(
                                            "owner_phone", "VARCHAR", true, false, null),
                                    new TableMeta.Column(
                                            "secret_tag", "VARCHAR", true, false, null)));

            Clock clock = Clock.fixed(Instant.parse("2026-12-24T10:00:00Z"), ZoneOffset.UTC);
            List<FieldValueProfile> profiles =
                    FieldValueProfiler.profileTable(
                            conn, "t1", "warehouse", meta, Set.of("secret_tag"), clock);

            assertThat(profiles).hasSize(4);

            FieldValueProfile level =
                    profiles.stream()
                            .filter(p -> p.columnName().equals("shop_level"))
                            .findFirst()
                            .orElseThrow();
            assertThat(level.protectedColumn()).isFalse();
            assertThat(level.sampledRows()).isEqualTo(4);
            assertThat(level.nullCount()).isEqualTo(1);
            assertThat(level.distinctCount()).isEqualTo(3);
            assertThat(level.fallbackCodes()).extracting(v -> v.value()).containsExactly("-1");
            assertThat(FallbackValueDetector.formatNote(level.fallbackCodes(), level.sampledRows()))
                    .contains("-1(25.0%)");

            // "hotel_name" must not be misclassified as "tel".
            FieldValueProfile hotel =
                    profiles.stream()
                            .filter(p -> p.columnName().equals("hotel_name"))
                            .findFirst()
                            .orElseThrow();
            assertThat(hotel.protectedColumn()).isFalse();
            assertThat(hotel.topValues()).isNotEmpty();

            // PII by name ("owner_phone") and explicit protected column ("secret_tag"): zero values
            // sampled.
            for (String sensitive : List.of("owner_phone", "secret_tag")) {
                FieldValueProfile p =
                        profiles.stream()
                                .filter(x -> x.columnName().equals(sensitive))
                                .findFirst()
                                .orElseThrow();
                assertThat(p.protectedColumn()).isTrue();
                assertThat(p.sampledRows()).isEqualTo(4);
                assertThat(p.minValue()).isNull();
                assertThat(p.maxValue()).isNull();
                assertThat(p.topValues()).isEmpty();
                assertThat(p.fallbackCodes()).isEmpty();
            }
        }
    }
}

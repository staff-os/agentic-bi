package io.staffos.app.store;

import io.staffos.datasource.FieldValueProfile;
import io.staffos.datasource.ValueCount;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Tenant-isolated JDBC store for sanitized {@link FieldValueProfile} records (V42). */
@Repository
public class FieldValueProfileStore {
    private static final TypeReference<List<ValueCount>> VALUE_LIST = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public FieldValueProfileStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Replaces all stored profiles for one table within a tenant and data source. */
    @org.springframework.transaction.annotation.Transactional
    public void replaceTable(
            String tenant,
            String dataSource,
            String tableName,
            String binding,
            List<FieldValueProfile> profiles) {
        jdbc.update(
                "DELETE FROM field_value_profile WHERE tenant = ? AND data_source = ? AND"
                        + " table_name = ?",
                tenant,
                dataSource,
                tableName);
        for (FieldValueProfile p : profiles) {
            jdbc.update(
                    """
                    INSERT INTO field_value_profile (
                      tenant, data_source, table_name, column_name, data_type, protected_column,
                      sampled_rows, null_count, distinct_count, min_value, max_value,
                      top_values_json, fallback_codes_json, profiled_at, binding_hash
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    tenant,
                    dataSource,
                    tableName,
                    p.columnName().toLowerCase(Locale.ROOT),
                    p.dataType(),
                    p.protectedColumn(),
                    p.sampledRows(),
                    p.nullCount(),
                    p.distinctCount(),
                    p.protectedColumn() ? null : p.minValue(),
                    p.protectedColumn() ? null : p.maxValue(),
                    p.protectedColumn() || p.topValues().isEmpty()
                            ? null
                            : json.writeValueAsString(p.topValues()),
                    p.protectedColumn() || p.fallbackCodes().isEmpty()
                            ? null
                            : json.writeValueAsString(p.fallbackCodes()),
                    Timestamp.from(p.profiledAt()),
                    binding);
        }
    }

    public List<FieldValueProfile> listByTable(
            String tenant, String dataSource, String tableName, String binding) {
        return jdbc.query(
                """
                SELECT tenant, data_source, table_name, column_name, data_type, protected_column,
                       sampled_rows, null_count, distinct_count, min_value, max_value,
                       top_values_json, fallback_codes_json, profiled_at
                FROM field_value_profile
                WHERE tenant = ? AND data_source = ? AND table_name = ? AND binding_hash = ?
                ORDER BY column_name
                """,
                this::mapRow,
                tenant,
                dataSource,
                tableName,
                binding);
    }

    private FieldValueProfile mapRow(ResultSet rs, int rowNum) throws SQLException {
        boolean isProtected = rs.getBoolean("protected_column");
        String topJson = rs.getString("top_values_json");
        String fallbackJson = rs.getString("fallback_codes_json");
        Timestamp ts = rs.getTimestamp("profiled_at");
        return new FieldValueProfile(
                rs.getString("tenant"),
                rs.getString("data_source"),
                rs.getString("table_name"),
                rs.getString("column_name"),
                rs.getString("data_type"),
                isProtected,
                rs.getLong("sampled_rows"),
                rs.getLong("null_count"),
                rs.getLong("distinct_count"),
                isProtected ? null : rs.getString("min_value"),
                isProtected ? null : rs.getString("max_value"),
                isProtected || topJson == null ? List.of() : json.readValue(topJson, VALUE_LIST),
                isProtected || fallbackJson == null
                        ? List.of()
                        : json.readValue(fallbackJson, VALUE_LIST),
                ts == null ? Instant.EPOCH : ts.toInstant());
    }
}

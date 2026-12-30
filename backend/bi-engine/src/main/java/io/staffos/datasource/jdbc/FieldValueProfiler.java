package io.staffos.datasource.jdbc;

import io.staffos.datasource.FieldValueProfile;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.ValueCount;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Generates sanitized, bounded value-domain profiles for synced physical tables.
 *
 * <p>Protected columns never have any value read out of the database: only in-database counts
 * ({@code COUNT(*)}, {@code nullCount}, {@code distinctCount}) are collected.
 */
public final class FieldValueProfiler {

    public static final int DEFAULT_SAMPLE_ROWS = 10_000;
    public static final int LOW_CARDINALITY_LIMIT = 50;
    public static final Duration PER_COLUMN_TIMEOUT = Duration.ofSeconds(2);
    public static final Duration TABLE_BUDGET = Duration.ofSeconds(8);

    private FieldValueProfiler() {}

    /** Profiles columns of {@code table} within {@link #TABLE_BUDGET}. */
    public static List<FieldValueProfile> profileTable(
            Connection connection,
            String tenant,
            String dataSource,
            TableMeta table,
            Set<String> protectedColumns,
            Clock clock)
            throws SQLException {
        Instant started = clock.instant();
        Instant deadline = started.plus(TABLE_BUDGET);
        TableProfiler.Names names = TableProfiler.Names.of(connection);
        String quotedTable = names.quoted(table.name());
        List<FieldValueProfile> out = new ArrayList<>();

        for (TableMeta.Column col : table.columns()) {
            if (clock.instant().isAfter(deadline)) {
                break;
            }
            boolean isProtected =
                    protectedColumns.contains(col.name().toLowerCase(Locale.ROOT))
                            || FallbackValueDetector.isProtectedColumnName(col.name())
                            || io.staffos.common.IdentifierSensitivity.level(col.remarks()) >= 2;
            out.add(
                    profileColumn(
                            connection,
                            names,
                            quotedTable,
                            tenant,
                            dataSource,
                            table.name(),
                            col,
                            isProtected,
                            clock.instant()));
        }
        return List.copyOf(out);
    }

    private static FieldValueProfile profileColumn(
            Connection connection,
            TableProfiler.Names names,
            String quotedTable,
            String tenant,
            String dataSource,
            String tableName,
            TableMeta.Column col,
            boolean isProtected,
            Instant now)
            throws SQLException {
        String quotedCol = names.quoted(col.name());
        String sql =
                "SELECT COUNT(*), COUNT(*) - COUNT("
                        + quotedCol
                        + "), COUNT(DISTINCT "
                        + quotedCol
                        + ")"
                        + (isProtected ? "" : ", MIN(" + quotedCol + "), MAX(" + quotedCol + ")")
                        + " FROM (SELECT "
                        + quotedCol
                        + " FROM "
                        + quotedTable
                        + names.firstRows(DEFAULT_SAMPLE_ROWS)
                        + ") bi_vp";

        long sampled = 0;
        long nullCount = 0;
        long distinctCount = 0;
        String minVal = null;
        String maxVal = null;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setQueryTimeout((int) Math.max(1, PER_COLUMN_TIMEOUT.toSeconds()));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    sampled = rs.getLong(1);
                    nullCount = rs.getLong(2);
                    distinctCount = rs.getLong(3);
                    if (!isProtected) {
                        Object minObj = rs.getObject(4);
                        Object maxObj = rs.getObject(5);
                        minVal = truncate(minObj == null ? null : String.valueOf(minObj));
                        maxVal = truncate(maxObj == null ? null : String.valueOf(maxObj));
                    }
                }
            }
        }

        List<ValueCount> topValues = List.of();
        List<ValueCount> fallbacks = List.of();
        if (!isProtected && distinctCount > 0 && distinctCount <= LOW_CARDINALITY_LIMIT) {
            topValues =
                    TableProfiler.distinctValues(
                            connection,
                            tableName,
                            col.name(),
                            LOW_CARDINALITY_LIMIT,
                            PER_COLUMN_TIMEOUT);
            fallbacks = FallbackValueDetector.detect(topValues);
        }

        return new FieldValueProfile(
                tenant,
                dataSource,
                tableName,
                col.name(),
                col.dataType(),
                isProtected,
                sampled,
                nullCount,
                distinctCount,
                minVal,
                maxVal,
                topValues,
                fallbacks,
                now);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 120 ? value.substring(0, 120) : value;
    }
}

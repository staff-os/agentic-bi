package io.staffos.datasource.jdbc;

import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.ValueCount;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

/**
 * Small read-only probes used while modeling: whether a join key is unique, how many base rows find
 * a match, and which values a column holds. Table and column names must come from a metadata sync;
 * they are quoted with the driver's quote character.
 */
public final class TableProfiler {
    private static final int DUPLICATE_SAMPLES = 5;

    private TableProfiler() {}

    /**
     * Checks a join from {@code base} to {@code lookup}.
     *
     * @param baseColumns base table columns, pairwise equal to {@code lookupColumns}
     * @param sampleRows how many base rows to look at for the match rate
     */
    public static JoinCheck checkJoin(
            Connection c,
            String base,
            String lookup,
            List<String> baseColumns,
            List<String> lookupColumns,
            int sampleRows,
            Duration timeout)
            throws SQLException {
        Names q = Names.of(c);
        return checkJoinFrom(
                c, q.quoted(base), lookup, baseColumns, lookupColumns, sampleRows, timeout, false);
    }

    /**
     * Checks a join from a validated read-only SQL base query to {@code lookup}.
     *
     * @param baseSql validated read-only SQL subquery (without surrounding parentheses)
     * @param baseColumns base result columns, pairwise equal to {@code lookupColumns}
     * @param sampleRows how many base rows to look at for the match rate
     */
    public static JoinCheck checkJoinSql(
            Connection c,
            String baseSql,
            String lookup,
            List<String> baseColumns,
            List<String> lookupColumns,
            int sampleRows,
            Duration timeout)
            throws SQLException {
        return checkJoinFrom(
                c,
                "(" + baseSql + ") bi_sq",
                lookup,
                baseColumns,
                lookupColumns,
                sampleRows,
                timeout,
                false);
    }

    /** 自动发现只取统计量。重复键检查不读取实际键值。 */
    public static JoinCheck inspect(
            Connection c, String base, String lookup, List<String> left, List<String> right)
            throws SQLException {
        return inspect(c, base, lookup, left, right, false);
    }

    /** 确认采用后多看一行，区分刚好达到上限与仍有未经核对的记录。 */
    public static JoinCheck inspect(
            Connection c,
            String base,
            String lookup,
            List<String> left,
            List<String> right,
            boolean requireComplete)
            throws SQLException {
        int limit = 10_000;
        var checked =
                checkJoinFrom(
                        c,
                        Names.of(c).quoted(base),
                        lookup,
                        left,
                        right,
                        requireComplete ? limit + 1 : limit,
                        Duration.ofSeconds(3),
                        true);
        if (requireComplete && checked.sampledRows() > limit) {
            return new JoinCheck(false, false, List.of(), 0, 0, "超出有限验键范围，请由管理员确认全量复核后发布");
        }
        return checked;
    }

    private static JoinCheck checkJoinFrom(
            Connection c,
            String baseFrom,
            String lookup,
            List<String> baseColumns,
            List<String> lookupColumns,
            int sampleRows,
            Duration timeout,
            boolean summary)
            throws SQLException {
        Names q = Names.of(c);
        StringJoiner keys = new StringJoiner(", ");
        StringJoiner notNull = new StringJoiner(" AND ");
        for (String col : lookupColumns) {
            keys.add(q.quoted(col));
            notNull.add(q.quoted(col) + " IS NOT NULL");
        }
        List<String> duplicates = new ArrayList<>();
        String dupSql =
                "SELECT "
                        + (summary ? "1" : keys)
                        + " FROM "
                        + q.quoted(lookup)
                        + " WHERE "
                        + notNull
                        + " GROUP BY "
                        + keys
                        + " HAVING COUNT(*) > 1";
        try (PreparedStatement ps = c.prepareStatement(dupSql)) {
            ps.setMaxRows(DUPLICATE_SAMPLES);
            ps.setQueryTimeout(seconds(timeout));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next() && duplicates.size() < DUPLICATE_SAMPLES) {
                    if (summary) {
                        return new JoinCheck(true, false, List.of(), 0, 0, null);
                    }
                    StringJoiner v = new StringJoiner(" / ");
                    for (int i = 1; i <= lookupColumns.size(); i++) {
                        v.add(String.valueOf(rs.getObject(i)));
                    }
                    duplicates.add(v.toString());
                }
            }
        }
        StringJoiner sampleCols = new StringJoiner(", ");
        StringJoiner missing = new StringJoiner(" OR ");
        StringJoiner on = new StringJoiner(" AND ");
        for (int i = 0; i < baseColumns.size(); i++) {
            missing.add("b.k" + i + " IS NULL");
            sampleCols.add(q.quoted(baseColumns.get(i)) + " AS k" + i);
            on.add("b.k" + i + " = l." + q.quoted(lookupColumns.get(i)));
        }
        String probe = "l." + q.quoted(lookupColumns.get(0));
        String matchSql =
                "SELECT COUNT(*), COUNT("
                        + probe
                        + ")"
                        + (summary ? ", COUNT(CASE WHEN " + missing + " THEN 1 END)" : "")
                        + " FROM (SELECT "
                        + (q.product() == Product.SQL_SERVER ? "TOP (" + sampleRows + ") " : "")
                        + sampleCols
                        + " FROM "
                        + baseFrom
                        + q.firstRows(sampleRows)
                        + ") b LEFT JOIN (SELECT DISTINCT "
                        + keys
                        + " FROM "
                        + q.quoted(lookup)
                        + ") l ON "
                        + on;
        try (PreparedStatement ps = c.prepareStatement(matchSql)) {
            ps.setQueryTimeout(seconds(timeout));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new JoinCheck(
                        true,
                        duplicates.isEmpty(),
                        duplicates,
                        rs.getLong(1),
                        rs.getLong(2),
                        null,
                        summary ? rs.getLong(3) : 0);
            }
        }
    }

    /** The most frequent values of a column, most frequent first; nulls are left out. */
    public static List<ValueCount> distinctValues(
            Connection c, String table, String column, int limit, Duration timeout)
            throws SQLException {
        Names q = Names.of(c);
        String col = q.quoted(column);
        String sql =
                "SELECT "
                        + col
                        + ", COUNT(*) FROM "
                        + q.quoted(table)
                        + " WHERE "
                        + col
                        + " IS NOT NULL GROUP BY "
                        + col
                        + " ORDER BY 2 DESC, 1";
        List<ValueCount> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setMaxRows(limit);
            ps.setQueryTimeout(seconds(timeout));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next() && out.size() < limit) {
                    out.add(new ValueCount(String.valueOf(rs.getObject(1)), rs.getLong(2)));
                }
            }
        }
        return out;
    }

    private enum Product {
        SQL_SERVER,
        ORACLE,
        OTHER
    }

    /**
     * How a server takes names and row limits.
     *
     * @param product the servers that differ
     * @param quote the character around names
     */
    record Names(Product product, String quote) {
        static Names of(Connection c) throws SQLException {
            var md = c.getMetaData();
            String q = md.getIdentifierQuoteString();
            Product p =
                    switch (String.valueOf(md.getDatabaseProductName())) {
                        case "Microsoft SQL Server" -> Product.SQL_SERVER;
                        case "Oracle" -> Product.ORACLE;
                        default -> Product.OTHER;
                    };
            return new Names(p, q == null || q.isBlank() ? "\"" : q.strip());
        }

        /** Fields hold lower-case names, and between quotes Oracle finds only the exact one. */
        String quoted(String identifier) {
            return PreviewReader.quoted(
                    product == Product.ORACLE ? identifier.toUpperCase(Locale.ROOT) : identifier,
                    quote);
        }

        /** The end of a select that needs its first rows; SQL Server says so at the start. */
        String firstRows(int n) {
            return switch (product) {
                case SQL_SERVER -> "";
                case ORACLE -> " FETCH FIRST " + n + " ROWS ONLY";
                case OTHER -> " LIMIT " + n;
            };
        }
    }

    private static int seconds(Duration timeout) {
        return (int) Math.max(1, timeout.toSeconds());
    }
}

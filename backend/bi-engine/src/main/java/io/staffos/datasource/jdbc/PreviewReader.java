package io.staffos.datasource.jdbc;

import io.staffos.common.mask.MaskPattern;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.TablePreview;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads the first rows of a table for the data source detail page. The table must come from a
 * metadata sync (never from user input), and its identifiers are quoted with the driver's own quote
 * character, so the statement cannot be anything but a plain select of that table.
 */
public final class PreviewReader {

    private static final int MAX_TEXT = 4000;

    private PreviewReader() {}

    /**
     * Reads up to {@code limit} rows.
     *
     * @param masked lower-case names of columns whose values must not be shown
     */
    public static TablePreview read(
            Connection c, TableMeta table, int limit, Duration timeout, Set<String> masked)
            throws SQLException {
        String quote = c.getMetaData().getIdentifierQuoteString();
        String q = quote == null || quote.isBlank() ? "\"" : quote.strip();
        String target =
                table.schema().isEmpty()
                        ? quoted(table.name(), q)
                        : quoted(table.schema(), q) + "." + quoted(table.name(), q);
        Map<String, MaskPattern> full = new HashMap<>();
        masked.forEach(m -> full.put(m, MaskPattern.FULL));
        return query(c, "SELECT * FROM " + target, List.of(), limit, timeout, full);
    }

    /**
     * Runs a read-only select the platform built itself (never user text) and reads up to {@code
     * limit} rows.
     *
     * @param params values bound to the statement's {@code ?} placeholders, in order
     * @param masked lower-case column labels whose values must not be shown in full, with how they
     *     are masked
     */
    public static TablePreview query(
            Connection c,
            String sql,
            List<Object> params,
            int limit,
            Duration timeout,
            Map<String, MaskPattern> masked)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            ps.setMaxRows(limit);
            ps.setFetchSize(limit);
            ps.setQueryTimeout((int) Math.max(1, timeout.toSeconds()));
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                List<String> columns = new ArrayList<>();
                List<String> hidden = new ArrayList<>();
                MaskPattern[] mask = new MaskPattern[md.getColumnCount() + 1];
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    String label = md.getColumnLabel(i);
                    columns.add(label);
                    mask[i] = masked.get(label.toLowerCase(Locale.ROOT));
                    if (mask[i] != null) {
                        hidden.add(label);
                    }
                }
                List<List<Object>> rows = new ArrayList<>();
                while (rs.next() && rows.size() < limit) {
                    List<Object> row = new ArrayList<>(columns.size());
                    for (int i = 1; i <= columns.size(); i++) {
                        Object v = readable(rs.getObject(i));
                        MaskPattern m = mask[i];
                        row.add(m != null && v != null ? m.apply(v) : value(v));
                    }
                    rows.add(row);
                }
                return new TablePreview(columns, rows, hidden);
            }
        }
    }

    static String quoted(String identifier, String quote) {
        return quote + identifier.replace(quote, quote + quote) + quote;
    }

    static @org.jspecify.annotations.Nullable Object formatValue(
            @org.jspecify.annotations.Nullable Object v) {
        return value(v);
    }

    /** The start of a long text, which Oracle hands out as a locator. */
    static @org.jspecify.annotations.Nullable Object readable(
            @org.jspecify.annotations.Nullable Object v) throws SQLException {
        return v instanceof java.sql.Clob c ? c.getSubString(1, MAX_TEXT) : v;
    }

    private static @org.jspecify.annotations.Nullable Object value(
            @org.jspecify.annotations.Nullable Object v) {
        if (v == null || v instanceof String || v instanceof Boolean) {
            return v;
        }
        if (v instanceof BigDecimal b) {
            return b.toPlainString();
        }
        if (v instanceof Number) {
            return v;
        }
        if (v instanceof byte[] bytes) {
            return "<二进制 " + bytes.length + " 字节>";
        }
        return String.valueOf(v);
    }
}

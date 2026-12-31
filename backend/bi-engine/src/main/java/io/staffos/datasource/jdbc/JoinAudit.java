package io.staffos.datasource.jdbc;

import io.staffos.datasource.jdbc.TableProfiler.Names;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 只取一行统计量。复合主键按原类型分组，不能串接成字符串去重。 */
public record JoinAudit(
        long beforeRows,
        long afterRows,
        @Nullable Long beforeIdentities,
        @Nullable Long afterIdentities,
        long unmatchedRows,
        long multipleRows,
        long nullRows,
        long duplicateGroups,
        List<Sum> sums) {
    public record Sum(@Nullable BigDecimal before, @Nullable BigDecimal after) {}

    public JoinAudit {
        sums = List.copyOf(sums);
    }

    /** 直接统计左关联结果，再独立按主表行计算缺失和多重匹配，避免将扩出的行数当成重复匹配行数。 */
    public static JoinAudit read(
            Connection connection,
            String base,
            String lookup,
            List<String> left,
            List<String> right,
            List<String> primary,
            List<String> measures,
            Duration timeout)
            throws SQLException {
        Names q = Names.of(connection);
        String source = q.quoted(base) + " b";
        String target = q.quoted(lookup);
        StringJoiner on = new StringJoiner(" AND ");
        StringJoiner match = new StringJoiner(" AND ");
        StringJoiner projection = new StringJoiner(", ");
        StringJoiner missing = new StringJoiner(" OR ");
        for (int i = 0; i < left.size(); i++) {
            String from = "b." + q.quoted(left.get(i));
            String to = q.quoted(right.get(i));
            on.add(from + " = l." + to);
            match.add(from + " = l.k" + i);
            projection.add(to + " AS k" + i);
            missing.add(from + " IS NULL");
        }
        String joined = source + " LEFT JOIN " + target + " l ON " + on;
        String keys = right.stream().map(q::quoted).collect(Collectors.joining(", "));
        String notNull =
                right.stream()
                        .map(k -> q.quoted(k) + " IS NOT NULL")
                        .collect(Collectors.joining(" AND "));
        String groups = " FROM " + target + " WHERE " + notNull + " GROUP BY " + keys;
        StringBuilder sql =
                new StringBuilder("SELECT x.n, y.n, z.orphans, z.multi, z.absent, d.groups_n");
        if (!primary.isEmpty()) {
            sql.append(", p.id_n, r.id_n");
        }
        StringBuilder totals = new StringBuilder("SELECT COUNT(*) AS n");
        for (int i = 0; i < measures.size(); i++) {
            sql.append(", x.v").append(i).append(", y.v").append(i);
            totals.append(", SUM(b.").append(q.quoted(measures.get(i))).append(") AS v").append(i);
        }
        sql.append(" FROM (")
                .append(totals)
                .append(" FROM ")
                .append(source)
                .append(") x")
                .append(" CROSS JOIN (")
                .append(totals)
                .append(" FROM ")
                .append(joined)
                .append(") y")
                .append(
                        " CROSS JOIN (SELECT COUNT(CASE WHEN COALESCE(l.hits, 0) = 0 THEN 1 END) AS"
                                + " orphans,")
                .append(" COUNT(CASE WHEN l.hits > 1 THEN 1 END) AS multi,")
                .append(" COUNT(CASE WHEN ")
                .append(missing)
                .append(" THEN 1 END) AS absent")
                .append(" FROM ")
                .append(source)
                .append(" LEFT JOIN (SELECT ")
                .append(projection)
                .append(", COUNT(*) AS hits")
                .append(groups)
                .append(") l ON ")
                .append(match)
                .append(") z")
                .append(" CROSS JOIN (SELECT COUNT(*) AS groups_n FROM (SELECT 1 AS dup")
                .append(groups)
                .append(" HAVING COUNT(*) > 1) g) d");
        if (!primary.isEmpty()) {
            String pk =
                    primary.stream()
                            .map(column -> "b." + q.quoted(column))
                            .collect(Collectors.joining(", "));
            sql.append(identities(source, pk))
                    .append(" p")
                    .append(identities(joined, pk))
                    .append(" r");
        }
        try (var statement = connection.prepareStatement(sql.toString())) {
            statement.setQueryTimeout(Math.max(1, Math.toIntExact(timeout.toSeconds())));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("没有返回关联统计");
                }
                int pos = 7;
                Long before = primary.isEmpty() ? null : count(rows, pos++);
                Long after = primary.isEmpty() ? null : count(rows, pos++);
                List<Sum> sums = new ArrayList<>();
                for (int i = 0; i < measures.size(); i++) {
                    sums.add(new Sum(rows.getBigDecimal(pos++), rows.getBigDecimal(pos++)));
                }
                return new JoinAudit(
                        count(rows, 1),
                        count(rows, 2),
                        before,
                        after,
                        count(rows, 3),
                        count(rows, 4),
                        count(rows, 5),
                        count(rows, 6),
                        sums);
            }
        }
    }

    private static String identities(String from, String pk) {
        return " CROSS JOIN (SELECT COUNT(*) AS id_n FROM (SELECT 1 AS k FROM "
                + from
                + " GROUP BY "
                + pk
                + ") ids)";
    }

    private static long count(ResultSet rows, int index) throws SQLException {
        long value = rows.getLong(index);
        if (rows.wasNull() || value < 0) {
            throw new SQLException("关联统计未完成");
        }
        return value;
    }
}

package io.staffos.modeling;

import io.staffos.query.acl.RowFilter;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/** Renders the permission engine's row filters as a WHERE clause with {@code ?} parameters. */
final class RowSql {
    private RowSql() {}

    /**
     * The filters joined by AND; empty when there are none.
     *
     * @param filters row filters of one dataset for one user
     * @param params receives the bound values in order
     * @return the condition, without {@code WHERE}
     */
    static String where(List<RowFilter> filters, List<Object> params) {
        StringJoiner where = new StringJoiner(" AND ");
        for (RowFilter rf : filters) {
            if (rf instanceof RowFilter.In in) {
                where.add(in(in, params));
                continue;
            }
            List<List<RowFilter.In>> branches = ((RowFilter.AnyOf) rf).branches();
            if (branches.isEmpty()) {
                where.add("1 = 0");
                continue;
            }
            StringJoiner or = new StringJoiner(" OR ", "(", ")");
            for (List<RowFilter.In> branch : branches) {
                StringJoiner and = new StringJoiner(" AND ", "(", ")");
                branch.forEach(b -> and.add(in(b, params)));
                or.add(and.toString());
            }
            where.add(or.toString());
        }
        return where.toString();
    }

    private static String in(RowFilter.In in, List<Object> params) {
        if (in.values().isEmpty()) {
            return "1 = 0";
        }
        StringJoiner list = new StringJoiner(", ", in.field().expr() + in.operator() + "(", ")");
        for (String v : in.values()) {
            list.add("?");
            params.add(v);
        }
        return list.toString();
    }

    /** 预览语句及其参数，参数按语句中出现的先后排列。 */
    record Preview(String text, List<Object> params) {}

    /**
     * 读取前若干行的语句。分段底表的起止日期写在 FROM 中，参数排在行权限参数之前。
     *
     * @param where 行权限条件，没有时为空字符串
     * @param filter 行权限条件的参数
     */
    static Preview preview(
            Dataset ds,
            List<DatasetField> shown,
            String where,
            List<Object> filter,
            String dialect) {
        String select =
                shown.stream()
                        .map(f -> f.expr() + " AS " + f.key())
                        .collect(Collectors.joining(", "));
        List<Object> params = new ArrayList<>();
        String from = SpecCompiler.from(ds, select + where, dialect, params);
        String sql = "SELECT " + select + " FROM " + from;
        if (where.isEmpty()) {
            return new Preview(sql, params);
        }
        params.addAll(filter);
        return new Preview(sql + " WHERE " + where, params);
    }
}

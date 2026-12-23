package io.staffos.modeling;

import io.staffos.query.acl.RowFilter;
import java.util.List;
import java.util.StringJoiner;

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
}

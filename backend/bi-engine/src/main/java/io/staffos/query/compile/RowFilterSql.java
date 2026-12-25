package io.staffos.query.compile;

import io.staffos.query.acl.RowFilter;
import java.util.List;
import java.util.Set;

/** The predicate of a row permission. */
final class RowFilterSql {
    private RowFilterSql() {}

    /**
     * @param aliases gains the tables the predicate reads
     */
    static Sql of(RowFilter rf, Set<String> aliases, Dialect dialect) {
        if (rf instanceof RowFilter.In in) {
            aliases.addAll(in.field().uses());
            return Predicates.inList(in.field().expr(), in.values(), in.exclude(), dialect);
        }
        RowFilter.AnyOf any = (RowFilter.AnyOf) rf;
        if (any.branches().isEmpty()) {
            return new Sql().add("1 = 0");
        }
        Sql or = new Sql().add("(");
        for (int i = 0; i < any.branches().size(); i++) {
            or.add(i == 0 ? "(" : " OR (");
            List<RowFilter.In> branch = any.branches().get(i);
            for (int j = 0; j < branch.size(); j++) {
                RowFilter.In in = branch.get(j);
                aliases.addAll(in.field().uses());
                or.add(j == 0 ? "" : " AND ")
                        .add(
                                Predicates.inList(
                                        in.field().expr(), in.values(), in.exclude(), dialect));
            }
            or.add(")");
        }
        return or.add(")");
    }
}

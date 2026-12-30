package io.staffos.query.compile;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * SQL text with positional bind parameters kept in step. Values are never concatenated into the
 * text; only identifiers that passed validation are.
 */
final class Sql {
    private final StringBuilder text = new StringBuilder();
    private final List<Object> params = new ArrayList<>();

    Sql add(String s) {
        text.append(s);
        return this;
    }

    Sql param(Object value) {
        text.append('?');
        params.add(value);
        return this;
    }

    /** As {@link #param(Object)}, written the way the dialect needs dates to be. */
    Sql param(Object value, Dialect dialect) {
        text.append(value instanceof LocalDate ? dialect.dateParam() : "?");
        params.add(value);
        return this;
    }

    Sql add(Sql other) {
        text.append(other.text);
        params.addAll(other.params);
        return this;
    }

    static Sql of(String rawSql, List<Object> boundParams) {
        Sql s = new Sql();
        s.text.append(rawSql);
        s.params.addAll(boundParams);
        return s;
    }

    boolean isEmpty() {
        return text.length() == 0;
    }

    String text() {
        return text.toString();
    }

    List<Object> params() {
        return List.copyOf(params);
    }
}

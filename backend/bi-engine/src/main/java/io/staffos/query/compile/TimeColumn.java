package io.staffos.query.compile;

import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.Dataset.DatasetField;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * SQL for a dataset's time field. Periods are whole days, but the column may be a timestamp, where
 * one calendar day has many values.
 */
final class TimeColumn {
    private TimeColumn() {}

    private static boolean hasTimeOfDay(DatasetField field, Dialect dialect) {
        String type = field.dataType().toUpperCase(Locale.ROOT);
        return type.startsWith("TIMESTAMP")
                || type.contains("DATETIME")
                || type.startsWith("DATE") && dialect.datesHaveTime();
    }

    /** The calendar day of the field, read through {@code expr}. */
    static String day(DatasetField field, String expr, Dialect dialect) {
        return hasTimeOfDay(field, dialect) ? dialect.day(expr) : expr;
    }

    /**
     * Keeps the days of a period, both ends included. A timestamp is compared with the day after the
     * last one, because {@code BETWEEN} would end at midnight and lose the last day; the column stays
     * bare so indexes and partitions still apply.
     */
    static Sql inPeriod(DatasetField field, String expr, Period p, Dialect dialect) {
        Sql range = between(field, expr, p, dialect);
        ResolvedTime.Days only = p.only();
        if (only == null) {
            return range;
        }
        if (only.dates().isEmpty()) {
            return new Sql().add("1 = 0");
        }
        // 列出较少的一边：一个月的工作日写成排除周末和节假日。
        Set<LocalDate> kept = new HashSet<>(only.dates());
        List<Object> left =
                p.start()
                        .datesUntil(p.end().plusDays(1))
                        .filter(d -> !kept.contains(d))
                        .map(d -> (Object) d)
                        .toList();
        if (left.isEmpty()) {
            return range;
        }
        boolean fewer = left.size() < kept.size();
        return range.add(" AND ")
                .add(
                        Predicates.predicate(
                                day(field, expr, dialect),
                                fewer ? "not_in" : "in",
                                fewer ? left : List.copyOf(only.dates()),
                                dialect));
    }

    /** 限定在一段日期内，两端都包含；为空的一端不限制。 */
    static Sql within(
            DatasetField field,
            String expr,
            @Nullable LocalDate from,
            @Nullable LocalDate to,
            Dialect dialect) {
        if (from != null && to != null) {
            return between(field, expr, new Period(from, to), dialect);
        }
        if (from != null) {
            return new Sql().add(expr + " >= ").param(from, dialect);
        }
        if (to == null) {
            throw new IllegalArgumentException("日期段至少需要一端");
        }
        return hasTimeOfDay(field, dialect)
                ? new Sql().add(expr + " < ").param(to.plusDays(1), dialect)
                : new Sql().add(expr + " <= ").param(to, dialect);
    }

    private static Sql between(DatasetField field, String expr, Period p, Dialect dialect) {
        if (hasTimeOfDay(field, dialect)) {
            return new Sql()
                    .add(expr + " >= ")
                    .param(p.start(), dialect)
                    .add(" AND " + expr + " < ")
                    .param(p.end().plusDays(1), dialect);
        }
        return new Sql()
                .add(expr + " BETWEEN ")
                .param(p.start(), dialect)
                .add(" AND ")
                .param(p.end(), dialect);
    }
}

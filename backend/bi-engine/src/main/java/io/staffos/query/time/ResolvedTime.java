package io.staffos.query.time;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Absolute dates a relative range resolved to, written into the result's lineage so the same
 * numbers can be reproduced later.
 *
 * @param start first day, inclusive
 * @param end last day, inclusive
 * @param compare comparison periods by name (wow, mom, ...)
 * @param timezone zone used to resolve "today"
 * @param calendar natural or fiscal
 * @param only the days counted when not all of them are
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ResolvedTime(
        LocalDate start,
        LocalDate end,
        Map<String, Period> compare,
        String timezone,
        String calendar,
        @Nullable Days only) {

    public ResolvedTime {
        compare = io.staffos.common.Copies.map(compare);
    }

    public ResolvedTime(
            LocalDate start,
            LocalDate end,
            Map<String, Period> compare,
            String timezone,
            String calendar) {
        this(start, end, compare, timezone, calendar, null);
    }

    /** The dates asked for, without the comparison. */
    public Period period() {
        return new Period(start, end, only);
    }

    /**
     * Days of one kind.
     *
     * @param kind workday, offday or holiday
     * @param dates every day of that kind within the range
     */
    public record Days(String kind, List<LocalDate> dates) {
        public Days {
            dates = io.staffos.common.Copies.list(dates);
        }
    }

    /**
     * A closed date range.
     *
     * @param start first day
     * @param end last day
     * @param only the days counted when not all of them are
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Period(LocalDate start, LocalDate end, @Nullable Days only) {
        public Period(LocalDate start, LocalDate end) {
            this(start, end, null);
        }

        /** How many days are counted. */
        public long days() {
            return only == null ? end.toEpochDay() - start.toEpochDay() + 1 : only.dates().size();
        }
    }
}

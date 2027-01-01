package io.staffos.query.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Time semantics of a query, modeled separately because most BI questions carry them.
 *
 * @param field time field key; defaults to the caliber's time field
 * @param grain day, week, month, quarter or year; groups by period unless comparing
 * @param range relative or absolute range
 * @param compare yoy, mom, wow or dod shift the range by a year, month, week or day; {@link #POP}
 *     is the period just before it; may be several
 * @param timezone IANA zone for resolving relative ranges
 * @param calendar natural or fiscal
 * @param days keeps only {@link #WORKDAY}, {@link #OFFDAY} or {@link #HOLIDAY} days of the range,
 *     by the tenant's holiday calendar
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TimeSpec(
        @Nullable String field,
        @Nullable String grain,
        @Nullable TimeRange range,
        List<String> compare,
        @Nullable String timezone,
        @Nullable String calendar,
        @Nullable String days) {

    /** 全部记录按当前状态统计，不应用日期过滤。 */
    public boolean allRecords() {
        return range != null && "all_records".equals(range.relative());
    }

    /** Period over period: the adjoining period of the same length, the 环比 of a rolling range. */
    public static final String POP = "pop";

    /** Days worked, make-up weekends included. */
    public static final String WORKDAY = "workday";

    /** Days not worked: public holidays and ordinary weekends. */
    public static final String OFFDAY = "offday";

    /** Announced public holidays only. */
    public static final String HOLIDAY = "holiday";

    public TimeSpec {
        compare = io.staffos.common.Copies.list(compare);
    }

    /** Every day of the range. */
    public TimeSpec(
            @Nullable String field,
            @Nullable String grain,
            @Nullable TimeRange range,
            List<String> compare,
            @Nullable String timezone,
            @Nullable String calendar) {
        this(field, grain, range, compare, timezone, calendar, null);
    }

    /** 改写时间条件的唯一入口：只写要改的部分，日期类型等其余内容自动保留。 */
    public Editor edit() {
        return new Editor(this);
    }

    /** 从已有对象出发的修改，没有提到的部分保持不变。 */
    public static final class Editor {
        private @Nullable String field;
        private @Nullable String grain;
        private @Nullable TimeRange range;
        private List<String> compare;
        private @Nullable String timezone;
        private @Nullable String calendar;
        private @Nullable String days;

        private Editor(TimeSpec from) {
            field = from.field;
            grain = from.grain;
            range = from.range;
            compare = from.compare;
            timezone = from.timezone;
            calendar = from.calendar;
            days = from.days;
        }

        public Editor field(@Nullable String next) {
            field = next;
            return this;
        }

        public Editor grain(@Nullable String next) {
            grain = next;
            return this;
        }

        public Editor range(@Nullable TimeRange next) {
            range = next;
            return this;
        }

        public Editor compare(List<String> next) {
            compare = next;
            return this;
        }

        public Editor timezone(@Nullable String next) {
            timezone = next;
            return this;
        }

        public Editor calendar(@Nullable String next) {
            calendar = next;
            return this;
        }

        public Editor days(@Nullable String next) {
            days = next;
            return this;
        }

        public TimeSpec build() {
            return new TimeSpec(field, grain, range, compare, timezone, calendar, days);
        }
    }

    /**
     * A relative range ({@code relative}, optional {@code n}) or an absolute one ({@code start},
     * {@code end}).
     *
     * @param relative e.g. last_n_weeks, this_month, ytd
     * @param n count for last_n_* ranges
     * @param start absolute start, inclusive
     * @param end absolute end, inclusive
     * @param lastYear the same holiday a year earlier, which a holiday is compared with; its dates
     *     move, so shifting by a year would miss it
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TimeRange(
            @Nullable String relative,
            @Nullable Integer n,
            @Nullable LocalDate start,
            @Nullable LocalDate end,
            @JsonProperty("last_year") @Nullable Span lastYear) {

        public TimeRange(
                @Nullable String relative,
                @Nullable Integer n,
                @Nullable LocalDate start,
                @Nullable LocalDate end) {
            this(relative, n, start, end, null);
        }

        public static TimeRange relative(String name, @Nullable Integer n) {
            return new TimeRange(name, n, null, null);
        }

        public static TimeRange absolute(LocalDate start, LocalDate end) {
            return new TimeRange(null, null, start, end);
        }
    }

    /**
     * A run of days.
     *
     * @param start first day, inclusive
     * @param end last day, inclusive
     */
    public record Span(LocalDate start, LocalDate end) {}
}

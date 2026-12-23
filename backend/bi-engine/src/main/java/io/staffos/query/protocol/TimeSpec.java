package io.staffos.query.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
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
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TimeSpec(
    @Nullable String field,
    @Nullable String grain,
    @Nullable TimeRange range,
    List<String> compare,
    @Nullable String timezone,
    @Nullable String calendar) {

  /** Period over period: the adjoining period of the same length, the 环比 of a rolling range. */
  public static final String POP = "pop";

  public TimeSpec {
    compare = io.staffos.common.Copies.list(compare);
  }

  /**
   * A relative range ({@code relative}, optional {@code n}) or an absolute one ({@code start},
   * {@code end}).
   *
   * @param relative e.g. last_n_weeks, this_month, ytd
   * @param n count for last_n_* ranges
   * @param start absolute start, inclusive
   * @param end absolute end, inclusive
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record TimeRange(
      @Nullable String relative,
      @Nullable Integer n,
      @Nullable LocalDate start,
      @Nullable LocalDate end) {
    public static TimeRange relative(String name, @Nullable Integer n) {
      return new TimeRange(name, n, null, null);
    }

    public static TimeRange absolute(LocalDate start, LocalDate end) {
      return new TimeRange(null, null, start, end);
    }
  }
}

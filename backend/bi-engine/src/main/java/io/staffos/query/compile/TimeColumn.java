package io.staffos.query.compile;

import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.Dataset.DatasetField;
import java.util.Locale;

/**
 * SQL for a dataset's time field. Periods are whole days, but the column may be a timestamp, where
 * one calendar day has many values.
 */
final class TimeColumn {
  private TimeColumn() {}

  private static boolean hasTimeOfDay(DatasetField field) {
    String type = field.dataType().toUpperCase(Locale.ROOT);
    return type.startsWith("TIMESTAMP") || type.contains("DATETIME");
  }

  /** The calendar day of the field, read through {@code expr}. */
  static String day(DatasetField field, String expr, Dialect dialect) {
    return hasTimeOfDay(field) ? dialect.day(expr) : expr;
  }

  /**
   * Keeps the days of a period, both ends included. A timestamp is compared with the day after the
   * last one, because {@code BETWEEN} would end at midnight and lose the last day; the column stays
   * bare so indexes and partitions still apply.
   */
  static Sql inPeriod(DatasetField field, String expr, Period p, Dialect dialect) {
    if (hasTimeOfDay(field)) {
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

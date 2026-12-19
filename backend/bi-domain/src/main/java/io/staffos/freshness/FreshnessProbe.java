package io.staffos.freshness;

import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.exec.RowSet;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Reads the latest date of a dataset: {@code MAX} of its time field over its base table. */
final class FreshnessProbe {
  static final Duration TIMEOUT = Duration.ofSeconds(10);
  private static final Pattern QUALIFIER = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*\\.");
  private static final DateTimeFormatter BASIC = DateTimeFormatter.BASIC_ISO_DATE;

  private FreshnessProbe() {}

  /**
   * The probe SQL, or empty when the dataset has no time field on its base table. Uses only
   * identifiers from the semantic model.
   */
  static Optional<String> sql(Dataset ds) {
    String key = ds.timeField();
    if (key == null || key.isBlank()) {
      return Optional.empty();
    }
    Optional<DatasetField> field = ds.field(key);
    if (field.isEmpty()) {
      return Optional.empty();
    }
    String expr = field.get().expr();
    Matcher m = QUALIFIER.matcher(expr);
    while (m.find()) {
      if (!m.group(1).equals(ds.baseAlias())) {
        return Optional.empty();
      }
    }
    return Optional.of(
        "SELECT MAX(" + expr + ") AS latest FROM " + ds.fromSource() + " " + ds.baseAlias());
  }

  /** Runs the probe; null when the table is empty. */
  static @Nullable LocalDate latest(QueryExecutor executor, Dataset ds, String sql, ZoneId zone) {
    RowSet rs = executor.execute(ds.dataSource(), sql, List.of(), TIMEOUT, 1);
    if (rs.rows().isEmpty()) {
      return null;
    }
    Map<String, Object> row = rs.rows().getFirst();
    Object v = row.isEmpty() ? null : row.values().iterator().next();
    return toDate(v, zone);
  }

  /** A date, timestamp, or date-like text or number as a date in the business time zone. */
  static @Nullable LocalDate toDate(@Nullable Object v, ZoneId zone) {
    return switch (v) {
      case null -> null;
      case LocalDate d -> d;
      case java.sql.Date d -> d.toLocalDate();
      case java.sql.Timestamp t -> LocalDate.ofInstant(t.toInstant(), zone);
      case LocalDateTime t -> t.toLocalDate();
      case OffsetDateTime t -> t.atZoneSameInstant(zone).toLocalDate();
      case ZonedDateTime t -> t.withZoneSameInstant(zone).toLocalDate();
      case Instant t -> LocalDate.ofInstant(t, zone);
      case java.util.Date d -> LocalDate.ofInstant(d.toInstant(), zone);
      case Number n -> text(String.valueOf(n.longValue()));
      default -> text(String.valueOf(v));
    };
  }

  private static LocalDate text(String s) {
    String t = s.trim();
    try {
      if (t.length() == 8 && t.chars().allMatch(Character::isDigit)) {
        return LocalDate.parse(t, BASIC);
      }
      return LocalDate.parse(t.length() > 10 ? t.substring(0, 10) : t);
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException("时间字段的值「" + t + "」不是日期", e);
    }
  }
}

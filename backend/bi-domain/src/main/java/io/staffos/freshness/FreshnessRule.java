package io.staffos.freshness;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A dataset's declared update time, written {@code T+N HH:MM}: after {@code HH:MM} each day the
 * data should include the day N days before today.
 *
 * @param lagDays N, 0 to {@value #MAX_LAG}
 * @param readyAt time of day the data is due, in the business time zone
 */
public record FreshnessRule(int lagDays, LocalTime readyAt) {
  public static final int MAX_LAG = 7;
  private static final Pattern FORMAT = Pattern.compile("T\\+(\\d) ([0-2]\\d:[0-5]\\d)");

  /** The rule a text declares; empty for an empty text. Throws for a malformed one. */
  public static Optional<FreshnessRule> parse(@Nullable String text) {
    if (text == null || text.isBlank()) {
      return Optional.empty();
    }
    String problem = problem(text);
    if (problem != null) {
      throw new IllegalArgumentException(problem);
    }
    Matcher m = FORMAT.matcher(text.trim());
    m.matches();
    return Optional.of(
        new FreshnessRule(Integer.parseInt(m.group(1)), LocalTime.parse(m.group(2))));
  }

  /** What is wrong with a declared text, or null when it is empty or well formed. */
  public static @Nullable String problem(@Nullable String text) {
    if (text == null || text.isBlank()) {
      return null;
    }
    Matcher m = FORMAT.matcher(text.trim());
    if (!m.matches()) {
      return "更新时效的格式应为「T+N HH:MM」，例如 T+1 06:00";
    }
    if (Integer.parseInt(m.group(1)) > MAX_LAG) {
      return "更新时效最多延迟 " + MAX_LAG + " 天";
    }
    try {
      LocalTime.parse(m.group(2));
    } catch (DateTimeParseException e) {
      return "更新时效的时间应在 00:00 到 23:59 之间";
    }
    return null;
  }

  /** The latest date the data should have at the given moment. */
  public LocalDate expected(ZonedDateTime now) {
    LocalDate today = now.toLocalDate();
    LocalDate due = today.minusDays(lagDays);
    return now.toLocalTime().isBefore(readyAt) ? due.minusDays(1) : due;
  }

  /** The text this rule is declared as. */
  public String text() {
    return "T+" + lagDays + " " + readyAt;
  }

  /** The rule in words, e.g. 每天 06:00 后应包含昨天的数据. */
  public String describe() {
    return "每天 " + readyAt + " 后应包含" + day(lagDays) + "的数据";
  }

  static String day(int lag) {
    return switch (lag) {
      case 0 -> "今天";
      case 1 -> "昨天";
      case 2 -> "前天";
      default -> lag + " 天前";
    };
  }
}

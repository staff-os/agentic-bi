package io.staffos.freshness;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A dataset's declared update time. {@code T+N HH:MM}: after {@code HH:MM} each day the data should
 * include the day N days before today. {@code H+N} or {@code H+N HH:MM-HH:MM}: at any time the data
 * should include the hour N hours ago, counting only the hours in which data is produced. Either
 * may end with {@code @column} to look at a partition column instead of the time field.
 *
 * @param lagDays N, 0 to {@value #MAX_LAG}; 0 for an hourly rule
 * @param readyAt time of day the data is due, in the business time zone; midnight for an hourly
 *     rule
 * @param hours the hourly rule; null for a daily one
 * @param column the partition column that is checked; null for the time field
 */
public record FreshnessRule(
        int lagDays, LocalTime readyAt, @Nullable Hours hours, @Nullable String column) {
    public static final int MAX_LAG = 7;
    public static final int MAX_HOURS = 24;
    private static final String TIME = "([0-2]\\d:[0-5]\\d)";
    private static final Pattern FORMAT =
            Pattern.compile(
                    "(?:T\\+(\\d) "
                            + TIME
                            + "|H\\+(\\d{1,2})(?: "
                            + TIME
                            + "-"
                            + TIME
                            + ")?)(?: @([A-Za-z_][A-Za-z0-9_]{0,63}))?");

    public FreshnessRule(int lagDays, LocalTime readyAt) {
        this(lagDays, readyAt, null, null);
    }

    /**
     * An hourly rule.
     *
     * @param lag N, 1 to {@value #MAX_HOURS}
     * @param from when data starts to be produced each day
     * @param to when it stops; midnight for the end of the day
     */
    public record Hours(int lag, LocalTime from, LocalTime to) {
        private int first() {
            return from.getHour();
        }

        /** The last hour that has data. */
        private int last() {
            return to.equals(LocalTime.MIDNIGHT) ? 23 : to.minusMinutes(1).getHour();
        }

        private LocalDateTime expected(LocalDateTime now) {
            LocalDateTime hour = now.minusHours(lag).truncatedTo(ChronoUnit.HOURS);
            if (hour.getHour() < first()) {
                return hour.toLocalDate().minusDays(1).atTime(last(), 0);
            }
            return hour.getHour() > last() ? hour.toLocalDate().atTime(last(), 0) : hour;
        }

        private String text() {
            boolean allDay = from.equals(LocalTime.MIDNIGHT) && to.equals(LocalTime.MIDNIGHT);
            return "H+" + lag + (allDay ? "" : " " + from + "-" + to);
        }
    }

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
        if (m.group(3) == null) {
            return Optional.of(
                    new FreshnessRule(
                            Integer.parseInt(m.group(1)),
                            LocalTime.parse(m.group(2)),
                            null,
                            m.group(6)));
        }
        boolean allDay = m.group(4) == null;
        Hours hours =
                new Hours(
                        Integer.parseInt(m.group(3)),
                        allDay ? LocalTime.MIDNIGHT : LocalTime.parse(m.group(4)),
                        allDay ? LocalTime.MIDNIGHT : LocalTime.parse(m.group(5)));
        return Optional.of(new FreshnessRule(0, LocalTime.MIDNIGHT, hours, m.group(6)));
    }

    /** What is wrong with a declared text, or null when it is empty or well formed. */
    public static @Nullable String problem(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher m = FORMAT.matcher(text.trim());
        if (!m.matches()) {
            return "更新时效的格式应为「T+N HH:MM」，例如 T+1 06:00；按小时更新时为「H+N」，例如 H+2";
        }
        for (int group : new int[] {2, 4, 5}) {
            if (m.group(group) != null && !time(m.group(group))) {
                return "更新时效的时间应在 00:00 到 23:59 之间";
            }
        }
        if (m.group(3) == null) {
            return Integer.parseInt(m.group(1)) > MAX_LAG ? "更新时效最多延迟 " + MAX_LAG + " 天" : null;
        }
        int lag = Integer.parseInt(m.group(3));
        if (lag < 1 || lag > MAX_HOURS) {
            return "按小时更新时，延迟应为 1 到 " + MAX_HOURS + " 小时";
        }
        if (m.group(4) != null
                && !LocalTime.parse(m.group(5)).equals(LocalTime.MIDNIGHT)
                && !LocalTime.parse(m.group(4)).isBefore(LocalTime.parse(m.group(5)))) {
            return "产生数据的时段，结束时间应晚于开始时间";
        }
        return null;
    }

    private static boolean time(String text) {
        try {
            LocalTime.parse(text);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    /** The latest date the data should have at the given moment. */
    public LocalDate expected(ZonedDateTime now) {
        LocalDateTime hour = expectedAt(now);
        if (hour != null) {
            return hour.toLocalDate();
        }
        LocalDate today = now.toLocalDate();
        LocalDate due = today.minusDays(lagDays);
        return now.toLocalTime().isBefore(readyAt) ? due.minusDays(1) : due;
    }

    /** The latest hour the data should have at the given moment; null for a daily rule. */
    public @Nullable LocalDateTime expectedAt(ZonedDateTime now) {
        return hours == null ? null : hours.expected(now.toLocalDateTime());
    }

    /** The last hour of a day that has data; null for a daily rule. */
    public @Nullable LocalDateTime endOf(LocalDate day) {
        return hours == null ? null : day.atTime(hours.last(), 0);
    }

    /** The text this rule is declared as. */
    public String text() {
        String rule = hours == null ? "T+" + lagDays + " " + readyAt : hours.text();
        return column == null ? rule : rule + " @" + column;
    }

    /** The rule in words, e.g. 每天 06:00 后应包含昨天的数据. */
    public String describe() {
        String by = column == null ? "" : "（按分区列 " + column + " 检查）";
        if (hours == null) {
            return "每天 " + readyAt + " 后应包含" + day(lagDays) + "的数据" + by;
        }
        boolean allDay = hours.text().indexOf(' ') < 0;
        return (allDay ? "" : "每天 " + hours.from() + "-" + hours.to() + " 产生数据，")
                + "应包含 "
                + hours.lag()
                + " 小时前的数据"
                + by;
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

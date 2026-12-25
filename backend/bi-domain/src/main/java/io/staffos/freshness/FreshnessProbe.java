package io.staffos.freshness;

import io.staffos.query.compile.CaliberTimeline;
import io.staffos.query.compile.CaliberTimeline.BaseSource;
import io.staffos.query.compile.Dialect;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.exec.RowSet;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Reads the latest date of a dataset: {@code MAX} of its time field over its base table. */
final class FreshnessProbe {
    static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Pattern QUALIFIER = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*\\.");
    private static final Pattern HOUR =
            Pattern.compile("(\\d{4})-?(\\d{2})-?(\\d{2})[ T]?(\\d{2})(?:(?:[:.]|\\d{2}).*)?");
    private static final DateTimeFormatter BASIC = DateTimeFormatter.BASIC_ISO_DATE;

    private FreshnessProbe() {}

    /**
     * The probe SQL, or empty when the dataset has no time field on its base table. Uses only
     * identifiers from the semantic model, or the partition column its rule names.
     */
    static Optional<BaseSource> sql(Dataset ds, Dialect dialect) {
        return expression(ds)
                .map(expr -> {
                    BaseSource base = CaliberTimeline.baseSource(ds, expr, dialect);
                    return new BaseSource(
                            "SELECT MAX("
                                    + expr
                                    + ") AS latest FROM "
                                    + base.text()
                                    + " "
                                    + ds.baseAlias(),
                            base.params());
                });
    }

    /** 是否能检查最新日期。 */
    static boolean probeable(Dataset ds) {
        return expression(ds).isPresent();
    }

    private static Optional<String> expression(Dataset ds) {
        String column = rule(ds).map(FreshnessRule::column).orElse(null);
        if (column != null) {
            return Optional.of(ds.baseAlias() + "." + column);
        }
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
        return Optional.of(expr);
    }

    /** The declared rule; empty when there is none or it is malformed. */
    static Optional<FreshnessRule> rule(Dataset ds) {
        try {
            return FreshnessRule.parse(ds.freshnessSla());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Runs the probe; null when the table is empty. */
    static @Nullable Object latest(QueryExecutor executor, Dataset ds, BaseSource sql) {
        RowSet rs = executor.execute(ds.dataSource(), sql.text(), sql.params(), TIMEOUT, 1);
        if (rs.rows().isEmpty()) {
            return null;
        }
        Map<String, Object> row = rs.rows().getFirst();
        return row.isEmpty() ? null : row.values().iterator().next();
    }

    /** The hour a value falls in, in the business time zone. A value without a time is refused. */
    static @Nullable LocalDateTime toHour(@Nullable Object v, ZoneId zone) {
        LocalDateTime at =
                switch (v) {
                    case null -> null;
                    case java.sql.Timestamp t -> LocalDateTime.ofInstant(t.toInstant(), zone);
                    case LocalDateTime t -> t;
                    case OffsetDateTime t -> t.atZoneSameInstant(zone).toLocalDateTime();
                    case ZonedDateTime t -> t.withZoneSameInstant(zone).toLocalDateTime();
                    case Instant t -> LocalDateTime.ofInstant(t, zone);
                    case Number n -> hourText(String.valueOf(n.longValue()));
                    default -> hourText(String.valueOf(v));
                };
        return at == null ? null : at.truncatedTo(ChronoUnit.HOURS);
    }

    /** 2026121409, 2026-12-14 09 and anything longer. */
    private static LocalDateTime hourText(String s) {
        Matcher m = HOUR.matcher(s.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("值「" + s.trim() + "」没有精确到小时，不能按小时检查");
        }
        try {
            return LocalDate.parse(m.group(1) + m.group(2) + m.group(3), BASIC)
                    .atTime(Integer.parseInt(m.group(4)), 0);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("时间字段的值「" + s.trim() + "」不是时间", e);
        }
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
            // yyyyMMdd, or yyyyMMddHH of an hourly partition
            if ((t.length() == 8 || t.length() == 10) && t.chars().allMatch(Character::isDigit)) {
                return LocalDate.parse(t.substring(0, 8), BASIC);
            }
            return LocalDate.parse(t.length() > 10 ? t.substring(0, 10) : t);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("时间字段的值「" + t + "」不是日期", e);
        }
    }
}

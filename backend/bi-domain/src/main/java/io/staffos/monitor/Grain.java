package io.staffos.monitor;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Set;

/** The period an alert checks: yesterday, last week or last month. */
public enum Grain {
    DAY("yesterday", "昨天", Set.of("dod", "wow", "yoy"), new History("last_n_days", "天", 7, 15, 42)),
    WEEK("last_week", "上周", Set.of("wow", "yoy"), new History("last_n_weeks", "周", 52, 8, 105)),
    MONTH("last_month", "上月", Set.of("mom", "yoy"), new History("last_n_months", "个月", 12, 8, 36));

    /**
     * The history an anomaly condition reads, the checked period included.
     *
     * @param relative the relative time range of the semantic query protocol
     * @param unit how a count of periods reads
     * @param season periods after which a pattern repeats
     * @param least fewest consecutive periods that can be judged; days need two whole weeks before
     *     the checked one, or a normal weekend looks like a jump
     * @param size periods read
     */
    record History(String relative, String unit, int season, int least, int size) {}

    private final String relative;
    private final String phrase;
    private final Set<String> compares;
    private final History history;

    Grain(String relative, String phrase, Set<String> compares, History history) {
        this.relative = relative;
        this.phrase = phrase;
        this.compares = compares;
        this.history = history;
    }

    /** The relative time range of the semantic query protocol. */
    public String relative() {
        return relative;
    }

    /** How the period reads in a sentence. */
    public String phrase() {
        return phrase;
    }

    /** Comparisons that make sense for this period. */
    public Set<String> compares() {
        return compares;
    }

    /**
     * What a change of this period is measured against when the rule does not say; days repeat
     * weekly.
     */
    String usual() {
        return this == MONTH ? "mom" : "wow";
    }

    History history() {
        return history;
    }

    /** The start of the period before the one starting on {@code start}. */
    LocalDate previous(LocalDate start) {
        return switch (this) {
            case DAY -> start.minusDays(1);
            case WEEK -> start.minusWeeks(1);
            case MONTH -> start.minusMonths(1);
        };
    }

    /** Checks run on the day after the period ends: daily, Mondays, the 1st. */
    public Cadence cadence(LocalTime time) {
        return switch (this) {
            case DAY -> Cadence.daily(time);
            case WEEK -> Cadence.weekly(List.of(DayOfWeek.MONDAY), time);
            case MONTH -> Cadence.monthly(1, time);
        };
    }

    /** First and last day of the period checked on {@code today}. */
    public LocalDate[] period(LocalDate today) {
        return switch (this) {
            case DAY -> new LocalDate[] {today.minusDays(1), today.minusDays(1)};
            case WEEK -> {
                LocalDate start =
                        today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                                .minusWeeks(1);
                yield new LocalDate[] {start, start.plusDays(6)};
            }
            case MONTH -> {
                LocalDate start = today.withDayOfMonth(1).minusMonths(1);
                yield new LocalDate[] {start, start.with(TemporalAdjusters.lastDayOfMonth())};
            }
        };
    }
}

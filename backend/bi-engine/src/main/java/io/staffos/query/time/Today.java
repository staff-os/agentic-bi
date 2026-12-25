package io.staffos.query.time;

import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.time.ResolvedTime.Period;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** What reading a time phrase depends on: the current day and the holidays known to a tenant. */
@FunctionalInterface
public interface Today {
    /** The day relative and calendar periods are counted from. */
    LocalDate today();

    /** The holidays a tenant has imported. */
    default HolidayCalendar holidays(String tenant) {
        return HolidayCalendar.NONE;
    }

    /** The dates a range covers today; the engine's default range when null. */
    default Period period(@Nullable TimeRange range) {
        Clock clock = Clock.fixed(today().atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        return new TimeResolver(clock, ZoneOffset.UTC, 1)
                .resolve(new TimeSpec(null, null, range, List.of(), null, null))
                .period();
    }
}

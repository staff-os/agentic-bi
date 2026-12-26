package io.staffos.goal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.goal.GoalTimeline.Event;
import io.staffos.goal.GoalTimeline.Kind;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class GoalTimelineTest {
    @Test
    void publicationBoundaryWithdrawalAndRestoration() {
        Instant t = Instant.parse("2026-03-10T00:00:00Z");
        var base = new Event(1, 1, Kind.SET, t, t);
        var edit = new Event(2, 3, Kind.SET, t.plusSeconds(1), t.plusSeconds(1));
        var close = new Event(3, 4, Kind.WITHDRAW, t.plusSeconds(2), t.plusSeconds(2));
        var restore = new Event(4, 5, Kind.SET, t.plusSeconds(3), t.plusSeconds(3));
        var events = List.of(close, base, restore, edit);
        var now = t.plusSeconds(4);
        assertThat(GoalTimeline.select(events, "AS_OF", t.minusNanos(1), now)).isEmpty();
        assertThat(GoalTimeline.select(events, "AS_OF", t.plusSeconds(1), now)).contains(edit);
        assertThat(GoalTimeline.select(events, "AS_OF", t.plusSeconds(2), now)).isEmpty();
        assertThat(GoalTimeline.select(events, "ORIGINAL", t.plusSeconds(2), now)).contains(base);
        assertThat(GoalTimeline.select(events, "CURRENT", null, now)).contains(restore);
        assertThatThrownBy(() -> GoalTimeline.select(events, "AS_OF", now.plusSeconds(2), now))
                .isInstanceOf(BiException.class);
    }

    @Test
    void laterPublicationCannotRewriteHistoryEvenWithEqualEffectiveTime() {
        var now = Instant.EPOCH;
        var first = new Event(1, 1, Kind.SET, now, now);
        var later = new Event(2, 2, Kind.SET, now.plusSeconds(1), now);
        assertThat(GoalTimeline.select(List.of(later, first), "CURRENT", null, now))
                .contains(first);
        assertThat(GoalTimeline.select(List.of(later, first), "CURRENT", null, now.plusSeconds(1)))
                .contains(later);
    }
}

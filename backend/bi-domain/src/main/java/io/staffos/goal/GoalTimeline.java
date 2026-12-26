package io.staffos.goal;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** 只有已经发布且已经生效的事件可见。撤销是事件，不能跳过后取旧版本。 */
public final class GoalTimeline {
    public enum Kind {
        SET,
        WITHDRAW
    }

    public record Event(
            long eventNo, long revision, Kind kind, Instant publishedAt, Instant effectiveAt) {}

    private GoalTimeline() {}

    public static Optional<Event> select(
            List<Event> events, String selector, @Nullable Instant asOf, Instant now) {
        if (!List.of("CURRENT", "ORIGINAL", "AS_OF").contains(selector)
                || ("AS_OF".equals(selector) && asOf == null)
                || ("CURRENT".equals(selector) && asOf != null)
                || (asOf != null && asOf.isAfter(now))) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "目标版本选择器或查询时点无效");
        }
        Instant cutoff = asOf == null ? now : asOf;
        var visible =
                events.stream()
                        .filter(e ->
                                !e.publishedAt().isAfter(cutoff)
                                        && !e.effectiveAt().isAfter(cutoff));
        var order = Comparator.comparing(Event::effectiveAt).thenComparingLong(Event::eventNo);
        if ("ORIGINAL".equals(selector)) {
            return visible.filter(e -> e.kind() == Kind.SET).min(order);
        }
        return visible.max(order).filter(e -> e.kind() == Kind.SET);
    }
}

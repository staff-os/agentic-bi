package io.staffos.app.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.app.diagnostics.OperationAnalytics.OperationAction;
import io.staffos.app.diagnostics.OperationAnalytics.Sample;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class OperationAnalyticsTest {
    private final Instant now = Instant.parse("2026-12-28T01:00:00Z");

    private Sample sample(
            String id,
            long hours,
            String state,
            String outcome,
            @Nullable String parent,
            int level) {
        var facts =
                new OperationSignals.Facts(
                        "QUERY", false, 4, parent != null, false, false, "", parent, null);
        var row =
                new Operation.Snapshot(
                        id,
                        "ASK",
                        now.minus(Duration.ofHours(hours)),
                        100,
                        state,
                        outcome,
                        "",
                        List.of(),
                        "",
                        false,
                        false,
                        30000,
                        facts,
                        null);
        return new Sample(
                row,
                level,
                level == 4 ? 15L : null,
                false,
                false,
                true,
                !"RUNNING".equals(state),
                OperationAction.NONE,
                OperationAction.NONE,
                now);
    }

    @Test
    void countsOnlyMatureExplicitChainsAndExcludesEarlyStops() {
        var rows =
                List.of(
                        sample("late", 1, "COMPLETED", "DATA", "a", 4),
                        sample("new", 2, "COMPLETED", "CLARIFICATION", null, 1),
                        sample("open", 3, "RUNNING", "UNKNOWN", null, 0),
                        sample("stop", 4, "STOPPED", "UNKNOWN", null, 3),
                        sample("answer2", 18, "COMPLETED", "DATA", "b", 4),
                        sample("answer", 20, "COMPLETED", "DATA", "c", 4),
                        sample("c", 22, "COMPLETED", "CLARIFICATION", "b", 1),
                        sample("b", 26, "COMPLETED", "CLARIFICATION", null, 4),
                        sample("a", 30, "COMPLETED", "CLARIFICATION", null, 4));
        var counts = OperationAnalytics.counts(rows);
        assertThat(counts.due()).isEqualTo(8);
        assertThat(counts.onTime()).isEqualTo(7);
        assertThat(counts.missingTerminal()).isOne();
        assertThat(counts.unknown()).isEqualTo(2);
        assertThat(counts.displayFailed()).isOne();
        assertThat(counts.p95Ms()).isEqualTo(15);
        var chain = OperationAnalytics.resolution(rows, now);
        assertThat(chain.mature()).isEqualTo(2);
        assertThat(chain.solved()).isOne();
        assertThat(chain.unanswered()).isOne();
        var view =
                OperationAnalytics.overview(
                        rows,
                        now,
                        72,
                        now.minus(Duration.ofDays(7)),
                        false,
                        0,
                        OperationAnalytics.Filter.ALL,
                        0);
        assertThat(view.intents())
                .extracting(OperationAnalytics.OperationSegment::key)
                .containsExactly("QUERY");
        assertThat(view.clarifications()).containsEntry("OTHER", 4);
        assertThat(view.trend()).hasSize(24);
        assertThat(view.current().questions()).isEqualTo(5);
    }
}

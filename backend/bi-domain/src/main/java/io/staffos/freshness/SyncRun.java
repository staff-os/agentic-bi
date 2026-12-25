package io.staffos.freshness;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The latest metadata sync of a data source, started by hand or by its schedule.
 *
 * @param dataSource data source key
 * @param state running, succeeded or failed
 * @param automatic started by the schedule
 * @param startedBy who started it
 * @param startedAt when it started; also identifies the run
 * @param finishedAt when it ended
 * @param message what it found, or why it failed
 * @param failures failed runs in a row
 * @param failingSince when the first of them ended; null after a success
 * @param affected published datasets the found structure breaks or changes
 */
public record SyncRun(
        String dataSource,
        State state,
        boolean automatic,
        String startedBy,
        Instant startedAt,
        @Nullable Instant finishedAt,
        @Nullable String message,
        int failures,
        @Nullable Instant failingSince,
        List<Affected> affected) {

    /** Progress of a run. */
    public enum State {
        RUNNING,
        OK,
        FAILED
    }

    /**
     * A published dataset whose tables or columns are gone or have another type.
     *
     * @param dataset dataset key
     * @param name dataset name
     * @param problems one line each
     */
    public record Affected(String dataset, String name, List<String> problems) {
        public Affected {
            problems = List.copyOf(problems);
        }
    }

    public SyncRun {
        affected = List.copyOf(affected);
    }

    static SyncRun start(
            String dataSource,
            boolean automatic,
            String user,
            Instant at,
            @Nullable SyncRun previous) {
        return new SyncRun(
                dataSource,
                State.RUNNING,
                automatic,
                user,
                at,
                null,
                null,
                previous == null ? 0 : previous.failures(),
                previous == null ? null : previous.failingSince(),
                List.of());
    }

    SyncRun succeeded(Instant at, String result, List<Affected> found) {
        return new SyncRun(
                dataSource, State.OK, automatic, startedBy, startedAt, at, result, 0, null, found);
    }

    SyncRun failed(Instant at, String reason) {
        Instant since = failingSince;
        return new SyncRun(
                dataSource,
                State.FAILED,
                automatic,
                startedBy,
                startedAt,
                at,
                reason,
                failures + 1,
                since == null ? at : since,
                List.of());
    }
}

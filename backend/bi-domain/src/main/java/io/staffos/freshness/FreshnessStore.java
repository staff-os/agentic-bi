package io.staffos.freshness;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Storage of probe results, data versions, sync schedules and sent notices. */
public interface FreshnessStore {

    Optional<FreshnessState> find(String dataset);

    List<FreshnessState> states();

    void save(FreshnessState state);

    /** The data source's version; 0 until it is first bumped. */
    long version(String dataSource);

    /** Increments the data source's version and returns the new value. */
    long bump(String dataSource);

    Optional<SyncSchedule> schedule(String tenant, String dataSource);

    List<SyncSchedule> schedules();

    void saveSchedule(SyncSchedule schedule);

    /** Minimal metadata for the source catalog, without messages or impact details. */
    record SyncProgress(String key, SyncRun.State state, Instant startedAt) {}

    /** Latest runs visible to this tenant, optionally restricted to a single source. */
    List<SyncProgress> syncProgress(String tenant, @Nullable String key);

    /** The latest metadata sync of a data source, running or finished. */
    Optional<SyncRun> syncRun(String dataSource);

    /**
     * Records that a sync starts, unless another one is running.
     *
     * @param staleBefore a run started before this died with its server and may be replaced
     * @return false when a sync is already running
     */
    boolean claimSync(SyncRun run, Instant staleBefore);

    /** Records how a run ended, unless a newer run replaced it. */
    void finishSync(SyncRun run);

    /**
     * Records that a notice about a dataset went out on a day; false when one already did.
     *
     * @param at when, for housekeeping
     */
    boolean claimNotice(String tenant, String dataset, LocalDate day, Instant at);
}

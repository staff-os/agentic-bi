package io.staffos.monitor;

import java.util.List;
import java.util.Optional;

/** Subscriptions, alert rules and their runs. */
public interface MonitorStore {

    /** Items of a tenant; {@code "*"} lists every tenant's (for the scheduler). */
    List<MonitorItem> list(String tenant);

    Optional<MonitorItem> find(String id);

    void insert(MonitorItem item);

    /**
     * Stores a changed item if its version is still the stored one.
     *
     * @return the item with its version raised, or empty when someone changed it first
     */
    Optional<MonitorItem> update(MonitorItem item);

    void delete(String id);

    /** Records a run; only the latest {@link #KEEP_RUNS} runs of an item are kept. */
    void addRun(MonitorRun run);

    /** Runs of an item, newest first. */
    List<MonitorRun> runs(String itemId, int limit);

    int KEEP_RUNS = 100;
}

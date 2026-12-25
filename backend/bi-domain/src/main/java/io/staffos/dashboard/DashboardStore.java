package io.staffos.dashboard;

import java.util.List;
import java.util.Optional;

/** Persistence for dashboards. */
public interface DashboardStore {

    /** Dashboards of a tenant; {@code "*"} lists every tenant's. */
    List<DashboardRecord> list(String tenant);

    Optional<DashboardRecord> find(String id);

    void insert(DashboardRecord r);

    /**
     * Replaces the record if its stored version is still {@code r.version()}; the stored version
     * becomes {@code r.version() + 1}.
     *
     * @return false when someone else saved first
     */
    boolean update(DashboardRecord r);

    /**
     * Like {@link #update}, and records what was published. Both happen or neither does.
     *
     * @param v the version being published
     * @param keep how many of the latest versions to keep; older ones are dropped
     * @return false when someone else saved first; nothing is recorded then
     */
    boolean publish(DashboardRecord r, DashboardVersion v, int keep);

    /** Published versions of a dashboard, newest first. */
    List<DashboardVersion> versions(String id);

    Optional<DashboardVersion> version(String id, int number);

    /** Deletes the dashboard and its version history. */
    void delete(String id);
}

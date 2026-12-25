package io.staffos.monitor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The anomalies found by alert rules, per recipient. */
public interface IncidentStore {

    /** A rule's anomalies that still go on, of every recipient. */
    List<AlertIncident> open(String itemId);

    /** A person's anomalies: those going on first, then the latest. */
    List<AlertIncident> list(String tenant, String user, int limit);

    Optional<AlertIncident> find(String id);

    void insert(AlertIncident incident);

    /** What a check changes: progress and recovery, never what the recipient wrote. */
    void progress(AlertIncident incident);

    /** What the recipient changes: handling and note, never the progress. */
    void handle(AlertIncident incident);

    void deleteOf(String itemId);

    /** Deletes anomalies that are over and have not changed since. */
    void purge(Instant before);
}

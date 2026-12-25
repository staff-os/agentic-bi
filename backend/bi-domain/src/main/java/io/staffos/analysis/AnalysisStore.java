package io.staffos.analysis;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Where saved analyses live. */
public interface AnalysisStore {

    /** Analyses of a tenant, newest change first. */
    List<AnalysisRecord> list(String tenant);

    /** Every tenant's analyses, for impact analysis. */
    List<AnalysisRecord> all();

    Optional<AnalysisRecord> get(String id);

    void insert(AnalysisRecord r);

    /**
     * Replaces an analysis if it has not changed since {@code expected}.
     *
     * @return false when someone else changed it first
     */
    boolean update(AnalysisRecord r, Instant expected);

    void delete(String id);
}

package io.staffos.monitor;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** The automatic analyses made for each person, to count them and not repeat one. */
public interface AnalysisLog {

    /**
     * One analysis.
     *
     * @param text what the message says, or null while it runs
     * @param verdict how it ended, or null while it runs and for analyses made before it was kept
     */
    record Entry(@Nullable String text, AlertAnalyst.@Nullable State verdict) {}

    /** A person's analysis of a finding, if there is one. */
    Optional<Entry> find(String tenant, String user, String finding);

    /**
     * Starts an analysis unless the person already has {@code limit} that day or the same finding is
     * being analyzed.
     */
    boolean begin(String tenant, String user, String finding, LocalDate day, Instant at, int limit);

    void finish(
            String tenant, String user, String finding, AlertAnalyst.State verdict, String text);

    /** Forgets an analysis that failed, so that a later check may try again. */
    void drop(String tenant, String user, String finding);

    void purge(Instant before);
}

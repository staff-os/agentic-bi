package io.staffos.monitor;

import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Whether the data behind some metrics has been updated. */
@FunctionalInterface
public interface DataReadiness {

    /** Everything always counts as ready and nothing is known about dates. */
    DataReadiness ALWAYS = (tenant, metrics, through) -> Check.READY;

    /**
     * The outcome of a check.
     *
     * @param ready the data is there
     * @param reason what is missing; empty when ready
     * @param latest the earliest latest date among the datasets read, when known
     */
    record Check(boolean ready, String reason, @Nullable LocalDate latest) {
        static final Check READY = new Check(true, "", null);
    }

    /**
     * Checks the datasets behind the metrics.
     *
     * @param through the last day the send reports on, when it needs data through that day
     */
    Check check(String tenant, List<String> metrics, @Nullable LocalDate through);
}

package io.staffos.monitor;

import io.staffos.common.Scope;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Explains why the metric of a fired alert moved, with the recipient's own permissions. */
@FunctionalInterface
public interface AlertAnalyst {

    /**
     * What to explain.
     *
     * @param metric metric key
     * @param range the checked period as a relative range of the semantic query protocol
     * @param compare what it is compared with
     * @param where dimension values it is limited to, the fired split value included
     */
    record Request(String metric, String range, String compare, Map<String, List<String>> where) {
        public Request {
            where = io.staffos.common.Copies.map(where);
        }
    }

    /** How an analysis ended. */
    enum State {
        /** It has a conclusion that passed the review. */
        CONCLUDED,
        /** The change is too small to explain, or there is nothing to compare with. */
        FLAT,
        /** The review found problems; the conclusion must not be sent. */
        REJECTED,
        /** A step failed. */
        FAILED
    }

    /**
     * The analysis.
     *
     * @param state how it ended
     * @param text the conclusion, or what the analysis found instead; null when there is nothing
     */
    record Result(State state, @Nullable String text) {}

    Result analyze(Request request, Scope scope);
}

package io.staffos.evolution;

import io.staffos.common.Scope;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import java.util.List;

/**
 * Metric management's review of caliber changes. Cards hand their change over to it, so a caliber
 * that comes from a conversation needs a second steward like any other.
 */
public interface CaliberReviews {

    /** Where a submitted caliber version stands. */
    enum State {
        REVIEW,
        /** Rejected by the reviewer or withdrawn; its author may edit and submit it again. */
        DRAFT,
        /** Approved, whether or not it still is the metric's current caliber. */
        APPROVED,
        /** The draft was deleted. */
        GONE
    }

    /**
     * Submits the metric's current caliber with other filters for review.
     *
     * @return the id of the version under review
     */
    String submit(Scope steward, String metric, List<FieldFilter> filters, String reason);

    State state(String caliber);

    /** Whether a submitted version still computes the same as {@code proposed}. */
    boolean computes(String caliber, MetricCaliber proposed);

    /** Approves a version; refused for the steward who submitted it. */
    void approve(Scope steward, String metric, String caliber);

    /** Goes back to the metric's previous caliber. */
    void rollback(Scope steward, String metric, String reason);
}

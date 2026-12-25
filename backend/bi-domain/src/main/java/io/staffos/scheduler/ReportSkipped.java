package io.staffos.scheduler;

/** A recipient gets no report this time, for a reason that is not a failure. */
public final class ReportSkipped extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /**
     * Skips a recipient.
     *
     * @param reason why, as shown to the schedule's owner; it must not say what the recipient may see
     */
    public ReportSkipped(String reason) {
        super(reason);
    }
}

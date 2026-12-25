package io.staffos.scheduler;

import org.jspecify.annotations.Nullable;

/**
 * How one recipient fared in a run that computes a report per recipient.
 *
 * @param user the recipient
 * @param state progress or result
 * @param detail what was queued, or why nothing was; never figures from the recipient's report
 * @param reportId the recipient's own report, which only they and the tenant's admins may open
 */
public record RecipientRun(String user, State state, String detail, @Nullable String reportId) {
    /** Progress or result. */
    public enum State {
        /** Not started, or to be taken up again after an interruption. */
        PENDING("等待生成"),
        RUNNING("生成中"),
        DELIVERED("已入队"),
        WITHHELD("审查未通过"),
        SKIPPED("跳过"),
        FAILED("失败");

        private final String label;

        State(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }
}

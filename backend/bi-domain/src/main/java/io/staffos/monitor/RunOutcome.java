package io.staffos.monitor;

import io.staffos.monitor.MonitorRun.RecipientResult;
import io.staffos.monitor.MonitorRun.Status;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The outcome of a run before it is stored.
 *
 * @param status overall status
 * @param summary one line
 * @param results per recipient
 */
record RunOutcome(Status status, String summary, List<RecipientResult> results) {

    static RunOutcome failed(String why) {
        return new RunOutcome(Status.FAILED, why, List.of());
    }

    /** Sums up recipients' results; {@code alert} runs count triggered and quiet instead of sent. */
    static RunOutcome of(List<RecipientResult> results, boolean alert) {
        long sent = count(results, Set.of(Status.SENT));
        long fired = count(results, Set.of(Status.TRIGGERED));
        long ok = count(results, Set.of(Status.SENT, Status.TRIGGERED, Status.QUIET));
        long skipped = count(results, Set.of(Status.SKIPPED));
        long failed = count(results, Set.of(Status.FAILED));
        Status status;
        if (alert) {
            status =
                    fired > 0
                            ? Status.TRIGGERED
                            : ok > 0 ? Status.QUIET : failed > 0 ? Status.FAILED : Status.SKIPPED;
        } else {
            status =
                    failed == 0
                            ? (sent > 0 ? Status.SENT : Status.SKIPPED)
                            : (sent > 0 ? Status.PARTIAL : Status.FAILED);
        }
        List<String> parts = new ArrayList<>();
        if (alert) {
            parts.add(fired > 0 ? "触发 " + fired + " 人" : ok > 0 ? "未触发" : "");
        } else if (sent > 0) {
            parts.add("已发送 " + sent + " 人");
        }
        if (skipped > 0) {
            parts.add("跳过 " + skipped + " 人");
        }
        if (failed > 0) {
            parts.add("失败 " + failed + " 人");
        }
        String summary = String.join("，", parts.stream().filter(s -> !s.isEmpty()).toList());
        return new RunOutcome(status, summary.isEmpty() ? "没有收件人" : summary, results);
    }

    private static long count(List<RecipientResult> results, Set<Status> of) {
        return results.stream().filter(r -> of.contains(r.status())).count();
    }
}

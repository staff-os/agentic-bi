package io.staffos.app.diagnostics;

import io.staffos.app.diagnostics.OperationAnalytics.OperationCounts;
import io.staffos.app.diagnostics.OperationAnalytics.Sample;
import io.staffos.app.diagnostics.ReleaseVersion.BuildRef;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 按操作开始时的构建归组。滚动发布期间不会按当前实例或切换时刻重标旧操作。 */
public final class ReleaseComparison {
    private ReleaseComparison() {}

    public record ReleaseReport(
            @Nullable BuildRef current,
            Instant from,
            Instant until,
            boolean limited,
            int invalid,
            int unattributed,
            int versions,
            List<ReleaseSlice> releases) {}

    public record ReleaseSlice(
            BuildRef build,
            Instant first,
            Instant last,
            ReleaseMetrics overall,
            ReleaseMetrics standard,
            ReleaseMetrics analysis) {}

    public record ReleaseMetrics(
            OperationCounts counts,
            int completedSamples,
            @Nullable Long serverP95ms,
            int missingSignals) {}

    private static ReleaseMetrics metrics(List<Sample> samples) {
        var counts = OperationAnalytics.counts(samples);
        long[] latency =
                samples.stream()
                        .filter(x -> x.complete() && x.saved())
                        .mapToLong(x -> x.s().elapsedMs())
                        .sorted()
                        .toArray();
        return new ReleaseMetrics(
                counts,
                latency.length,
                latency.length == 0 ? null : latency[(latency.length * 95 - 1) / 100],
                (int)
                        samples.stream()
                                .filter(x ->
                                        !x.persisted()
                                                || x.due()
                                                        && !x.saved()
                                                        && "RUNNING".equals(x.s().status()))
                                .count());
    }

    static ReleaseReport compare(
            @Nullable BuildRef current,
            List<Sample> rows,
            Instant from,
            Instant until,
            boolean limited,
            int invalid) {
        var groups = new LinkedHashMap<BuildRef, List<Sample>>();
        int unassigned = 0;
        for (Sample x : rows) {
            var build = x.s().release();
            if (build == null || build.version().isEmpty()) {
                unassigned++;
            } else {
                groups.computeIfAbsent(build, k -> new ArrayList<>()).add(x);
            }
        }
        var releases =
                groups.entrySet().stream()
                        .sorted(Comparator.comparing(e -> !e.getKey().equals(current)))
                        .limit(50)
                        .map(e -> {
                            var batch = e.getValue();
                            return new ReleaseSlice(
                                    e.getKey(),
                                    batch.getLast().s().startedAt(),
                                    batch.getFirst().s().startedAt(),
                                    metrics(batch),
                                    metrics(batch.stream().filter(x -> !x.analysis()).toList()),
                                    metrics(batch.stream().filter(Sample::analysis).toList()));
                        })
                        .toList();
        return new ReleaseReport(
                current, from, until, limited, invalid, unassigned, groups.size(), releases);
    }
}

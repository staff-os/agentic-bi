package io.staffos.query.protocol;

import io.staffos.common.Hashing;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Computes a sanitized structural difference between an AI-generated {@link SemanticQuery} and a
 * human-edited {@link SemanticQuery} for the continuous-learning feedback flywheel.
 *
 * <p>Strictly strips literal filter values and free text: only structural change kinds, metric/
 * dimension/field keys, and operators are recorded so sensitive business values never enter the
 * learning store.
 */
public final class SemanticQueryDifference {

    private SemanticQueryDifference() {}

    public enum ChangeKind {
        DATASET_SWITCHED,
        METRIC_REPLACED,
        METRIC_ADDED,
        METRIC_REMOVED,
        DIMENSION_CHANGED,
        FILTER_ADDED,
        FILTER_REMOVED,
        COMPARE_CHANGED,
        TIME_CHANGED
    }

    public record ChangeEntry(ChangeKind kind, String fieldKey, String summary) {}

    public record DifferenceSummary(String signature, List<ChangeEntry> changes) {
        public DifferenceSummary {
            changes = changes == null ? List.of() : List.copyOf(changes);
        }

        public boolean empty() {
            return changes.isEmpty();
        }
    }

    /** Computes the deterministic, value-free diff between {@code original} and {@code edited}. */
    public static DifferenceSummary compare(SemanticQuery original, SemanticQuery edited) {
        List<ChangeEntry> changes = new ArrayList<>();
        diffDataset(original, edited, changes);
        diffMetrics(original, edited, changes);
        diffDimensions(original, edited, changes);
        diffFilters(original.filters(), edited.filters(), changes);
        diffTime(original.time(), edited.time(), changes);

        String canonical =
                changes.stream()
                        .map(c -> c.kind().name() + ":" + c.fieldKey())
                        .sorted()
                        .collect(Collectors.joining("|"));
        String signature = changes.isEmpty() ? "" : Hashing.sha256(canonical).substring(0, 16);
        return new DifferenceSummary(signature, changes);
    }

    private static void diffDataset(
            SemanticQuery original, SemanticQuery edited, List<ChangeEntry> changes) {
        String origDs = Objects.toString(original.dataset(), "");
        String editDs = Objects.toString(edited.dataset(), "");
        if (!origDs.equals(editDs) && (!origDs.isEmpty() || !editDs.isEmpty())) {
            changes.add(
                    new ChangeEntry(
                            ChangeKind.DATASET_SWITCHED,
                            editDs.isEmpty() ? origDs : editDs,
                            origDs + " -> " + editDs));
        }
    }

    private static void diffMetrics(
            SemanticQuery original, SemanticQuery edited, List<ChangeEntry> changes) {
        Set<String> origMetrics = metricKeys(original);
        Set<String> editMetrics = metricKeys(edited);
        if (origMetrics.equals(editMetrics)) {
            return;
        }
        if (origMetrics.size() == 1 && editMetrics.size() == 1) {
            String from = origMetrics.iterator().next();
            String to = editMetrics.iterator().next();
            changes.add(new ChangeEntry(ChangeKind.METRIC_REPLACED, to, from + " -> " + to));
            return;
        }
        for (String added : editMetrics) {
            if (!origMetrics.contains(added)) {
                changes.add(new ChangeEntry(ChangeKind.METRIC_ADDED, added, "+" + added));
            }
        }
        for (String removed : origMetrics) {
            if (!editMetrics.contains(removed)) {
                changes.add(new ChangeEntry(ChangeKind.METRIC_REMOVED, removed, "-" + removed));
            }
        }
    }

    private static void diffDimensions(
            SemanticQuery original, SemanticQuery edited, List<ChangeEntry> changes) {
        Set<String> origDims = dimensionKeys(original);
        Set<String> editDims = dimensionKeys(edited);
        if (!origDims.equals(editDims)) {
            String summary = String.join(",", origDims) + " -> " + String.join(",", editDims);
            String key =
                    editDims.isEmpty() ? String.join(",", origDims) : String.join(",", editDims);
            changes.add(new ChangeEntry(ChangeKind.DIMENSION_CHANGED, key, summary));
        }
    }

    private static void diffFilters(
            @Nullable FilterNode original, @Nullable FilterNode edited, List<ChangeEntry> changes) {
        Set<String> origFilters = filterKeys(original);
        Set<String> editFilters = filterKeys(edited);
        for (String added : editFilters) {
            if (!origFilters.contains(added)) {
                changes.add(new ChangeEntry(ChangeKind.FILTER_ADDED, added, "+" + added));
            }
        }
        for (String removed : origFilters) {
            if (!editFilters.contains(removed)) {
                changes.add(new ChangeEntry(ChangeKind.FILTER_REMOVED, removed, "-" + removed));
            }
        }
    }

    private static void diffTime(
            @Nullable TimeSpec original, @Nullable TimeSpec edited, List<ChangeEntry> changes) {
        Set<String> origCompare = compareSet(original);
        Set<String> editCompare = compareSet(edited);
        if (!origCompare.equals(editCompare)) {
            changes.add(
                    new ChangeEntry(
                            ChangeKind.COMPARE_CHANGED,
                            String.join(",", editCompare),
                            String.join(",", origCompare)
                                    + " -> "
                                    + String.join(",", editCompare)));
        }
        String origRange = timeSignature(original);
        String editRange = timeSignature(edited);
        if (!origRange.equals(editRange)) {
            changes.add(
                    new ChangeEntry(
                            ChangeKind.TIME_CHANGED, editRange, origRange + " -> " + editRange));
        }
    }

    private static Set<String> metricKeys(SemanticQuery q) {
        Set<String> out = new LinkedHashSet<>();
        for (SemanticQuery.MetricRef m : q.metrics()) {
            out.add(m.metric());
        }
        return out;
    }

    private static Set<String> dimensionKeys(SemanticQuery q) {
        Set<String> out = new TreeSet<>();
        for (SemanticQuery.DimensionRef d : q.dimensions()) {
            String level = d.level();
            out.add(level != null && !level.isBlank() ? level : d.dimension());
        }
        return out;
    }

    private static Set<String> filterKeys(@Nullable FilterNode node) {
        Set<String> out = new TreeSet<>();
        if (node != null) {
            for (FilterNode leaf : node.leaves()) {
                if (leaf.field() != null && leaf.op() != null) {
                    out.add(leaf.field() + ":" + leaf.op());
                }
            }
        }
        return out;
    }

    private static Set<String> compareSet(@Nullable TimeSpec time) {
        if (time == null || time.compare() == null) {
            return Set.of();
        }
        return new TreeSet<>(time.compare());
    }

    private static String timeSignature(@Nullable TimeSpec time) {
        if (time == null) {
            return "";
        }
        String grain = Objects.toString(time.grain(), "");
        TimeSpec.TimeRange span = time.range();
        if (span == null) {
            return grain + "@";
        }
        String relative = span.relative();
        if (relative == null) {
            return grain + "@absolute";
        }
        Integer n = span.n();
        return grain + "@" + relative + (n == null ? "" : ":" + n);
    }
}

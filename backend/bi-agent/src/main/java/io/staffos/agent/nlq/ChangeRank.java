package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The ranking of a follow-up, which may go by a change: 环比下降最多的前5名.
 *
 * @param top how many are kept; null for no ranking
 * @param by as in {@link QuestionFrame#by()}
 */
record ChangeRank(@Nullable Integer top, boolean ascending, @Nullable String by) {
    private static final String FALL = "下降最多";
    private static final String RISE = "增长最多";

    /**
     * @param top the number the message says, or null
     * @param off whether the message takes the ranking away
     * @param metrics the metrics of the follow-up
     * @param calc what the follow-up calculates, or null
     */
    static ChangeRank next(
            @Nullable Integer top,
            boolean ascending,
            boolean off,
            Unsupported.Asked said,
            QuestionFrame prev,
            List<String> metrics,
            @Nullable String calc,
            SemanticModel model,
            Scope scope) {
        Conditions c = said.conditions();
        if (off || c.rank() != null) {
            return new ChangeRank(off ? null : top, ascending, c.rankedBy());
        }
        // 「前3名」只改条数，仍按上一轮的变化排名。
        boolean same = prev.by() != null && said.hits().isEmpty();
        if (top != null && !same) {
            return new ChangeRank(top, ascending, null);
        }
        String by = prev.by();
        if (by != null) {
            String measure = c.measure() == null ? by : c.measure();
            boolean points =
                    QuestionFrame.RATIO.equals(calc)
                            ? Ratio.sameUnit(metrics, model)
                            : Additive.changesInPoints(metrics.getFirst(), model, scope);
            if (Threshold.SHARE_POINTS.equals(by) && QuestionFrame.SHARE.equals(calc)) {
                return new ChangeRank(top == null ? prev.top() : top, prev.ascending(), by);
            }
            by =
                    points
                            ? Threshold.POINTS
                            : QuestionFrame.AMOUNT.equals(measure)
                                    ? QuestionFrame.AMOUNT
                                    : Threshold.CHANGE;
        }
        return new ChangeRank(top == null ? prev.top() : top, prev.ascending(), by);
    }

    /** The limits with 「下降的」 taken over to the metric that is ranked now. */
    List<Threshold> limits(
            List<Threshold> kept, QuestionFrame prev, List<String> metrics, @Nullable String calc) {
        Threshold before = moved(prev);
        if (by == null || before == null || !prev.thresholds().contains(before)) {
            return kept;
        }
        String metric =
                QuestionFrame.RATIO.equals(calc) ? QuestionFrame.RATIO_COLUMN : metrics.getFirst();
        if (metric.equals(before.metric()) && kind(by).equals(before.kind())
                || kept.stream().anyMatch(t -> t.ofChange() && t.metric().equals(metric))) {
            return kept;
        }
        List<Threshold> out = new ArrayList<>(kept);
        out.remove(before);
        out.addFirst(Change.moved(metric, kind(by), ascending));
        return out;
    }

    /** The condition 环比下降最多 implies, i.e. that the metric fell; null for other rankings. */
    static @Nullable Threshold moved(QuestionFrame f) {
        String by = f.by();
        return by == null ? null : Change.moved(f.changing(), kind(by), f.ascending());
    }

    /** 按变化量排名时，「下降的」仍按变化率判断。 */
    private static String kind(String by) {
        return QuestionFrame.AMOUNT.equals(by) ? Threshold.CHANGE : by;
    }

    /** 排名所看的变化，标签里写明是占比、比例还是指标本身的变化。 */
    static String named(QuestionFrame f) {
        return (Threshold.SHARE_POINTS.equals(f.by())
                        ? "占比"
                        : QuestionFrame.RATIO.equals(f.calc()) ? "比例" : "")
                + words(f);
    }

    /** The limits to spell out next to the ranking. */
    static Stream<Threshold> besides(QuestionFrame f) {
        Threshold implied = moved(f);
        return f.thresholds().stream().filter(t -> !t.equals(implied));
    }

    /** 环比下降最多, or 环比最低 when groups that rose are ranked too. */
    static String words(QuestionFrame f) {
        Threshold moved = moved(f);
        boolean only =
                moved != null
                        && f.thresholds().stream()
                                .anyMatch(t ->
                                        t.metric().equals(moved.metric())
                                                && Objects.equals(t.kind(), moved.kind())
                                                && t.op().charAt(0) == moved.op().charAt(0)
                                                && (f.ascending()
                                                        ? t.value().signum() <= 0
                                                        : t.value().signum() >= 0));
        return FrameText.compare(f)
                + (only ? f.ascending() ? FALL : RISE : f.ascending() ? "最低" : "最高");
    }

    /** How the change is measured. */
    static String measure(QuestionFrame f) {
        return switch (String.valueOf(f.by())) {
            case QuestionFrame.AMOUNT -> "按变化量";
            case Threshold.POINTS, Threshold.SHARE_POINTS -> "按百分点";
            default -> "按变化率";
        };
    }

    /** 「按变化量」没说看下降还是增长。 */
    static ParseOutcome.Clarify direction(String question, QuestionFrame f, SemanticModel model) {
        String compare = f.compare() == null ? "环比" : FrameText.compare(f);
        return new ParseOutcome.Clarify(
                "按变化排名时，要看下降的还是增长的？",
                "replace",
                question,
                Stream.of(FALL, RISE)
                        .map(w ->
                                FrameText.standalone(
                                                f.ranked(null, false)
                                                        .compared(null)
                                                        .limited(List.of()),
                                                model)
                                        + compare
                                        + w)
                        .map(q -> new ParseOutcome.Clarify.Option(q, q))
                        .toList(),
                true);
    }
}

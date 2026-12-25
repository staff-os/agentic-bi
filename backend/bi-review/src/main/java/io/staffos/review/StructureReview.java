package io.staffos.review;

import io.staffos.review.ReviewResult.Issue;
import io.staffos.review.ReviewResult.Verdict;
import io.staffos.review.Structure.Check;
import io.staffos.review.Structure.Finding;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 核对归因逻辑：拆解是否完整、贡献度和显著性是否成立、主要原因是否与定位一致。只看证据表里的数字，全部重新计算。 */
final class StructureReview {
    private static final String CURRENT = "current";
    private static final String PREVIOUS = "previous";
    private static final String DELTA = "delta";
    private static final String SHARE = "contribution";
    private static final String OVERALL = "overall";

    /** 浮点误差，相对于参与计算的数值。 */
    private static final double NOISE = 1e-9;

    private final ReviewRules rules;
    private final ReviewInput input;
    private final Map<String, Evidence> evidence = new HashMap<>();
    private final Map<String, Total> totals = new HashMap<>();
    private final List<Finding> findings = new ArrayList<>();
    private boolean partial;

    private StructureReview(ReviewRules rules, ReviewInput input) {
        this.rules = rules;
        this.input = input;
        input.supporting().forEach(e -> evidence.put(e.id(), e));
        input.report().evidence().forEach(e -> evidence.put(e.id(), e));
    }

    static Structure check(ReviewRules rules, ReviewInput input) {
        return new StructureReview(rules, input).run();
    }

    /** 一行的本期值、对比期值和变化量。 */
    private record Cells(double current, double previous, double delta) {
        /** 三个数都有才能核对。 */
        static @Nullable Cells of(Map<String, Object> row) {
            return row.get(CURRENT) instanceof Number c
                            && row.get(PREVIOUS) instanceof Number p
                            && row.get(DELTA) instanceof Number d
                    ? new Cells(c.doubleValue(), p.doubleValue(), d.doubleValue())
                    : null;
        }

        double scale() {
            return Math.max(1, Math.max(Math.abs(current), Math.abs(previous)));
        }
    }

    /** 总数。 */
    private record Total(double current, double previous, boolean significant) {
        double delta() {
            return current - previous;
        }

        Cells cells() {
            return new Cells(current, previous, delta());
        }
    }

    private Structure run() {
        declared();
        for (Shape s : input.shapes()) {
            if (s instanceof Shape.Total t) {
                total(t);
            }
        }
        for (Shape s : input.shapes()) {
            if (s instanceof Shape.Breakdown b) {
                breakdown(b);
            }
        }
        for (Shape s : input.shapes()) {
            if (s instanceof Shape.Path p) {
                path(p);
            }
        }
        input.causes().forEach(this::cause);
        return new Structure(findings, partial);
    }

    private void fail(Check check, int claim, String problem) {
        findings.add(new Finding(check, new Issue(claim, Verdict.FAIL, problem)));
    }

    private void insufficient(Check check, int claim, String problem) {
        findings.add(new Finding(check, new Issue(claim, Verdict.INSUFFICIENT_EVIDENCE, problem)));
    }

    private void declared() {
        Set<String> known = new HashSet<>();
        for (Shape s : input.shapes()) {
            known.add(s.evidenceId());
            if (!evidence.containsKey(s.evidenceId())) {
                insufficient(Check.DECLARED, -1, "缺少证据 " + s.evidenceId() + "，无法核对拆解过程");
            }
        }
        for (Evidence e : input.report().evidence()) {
            if (e.columns().contains(SHARE) && !known.contains(e.id())) {
                insufficient(Check.DECLARED, -1, "「" + e.title() + "」没有说明拆解方式，无法核对贡献度");
            }
        }
    }

    private void total(Shape.Total t) {
        Evidence e = evidence.get(t.evidenceId());
        if (e == null) {
            return;
        }
        Map<String, Object> row =
                e.rows().stream()
                        .filter(r -> t.metric().equals(String.valueOf(r.get("metric"))))
                        .findFirst()
                        .orElse(Map.of());
        if (!(row.get(CURRENT) instanceof Number c)
                || !(row.get(PREVIOUS) instanceof Number p)
                || !(row.get("change") instanceof Number stated)) {
            insufficient(Check.SIGNIFICANCE, -1, "「" + e.title() + "」缺少本期、对比期或变化，无法核对");
            return;
        }
        double current = c.doubleValue();
        double previous = p.doubleValue();
        // 对比期为 0 时没有变化率，不能说变化显著。
        double change =
                t.points()
                        ? current - previous
                        : previous == 0 ? 0 : (current - previous) / Math.abs(previous);
        if (Math.abs(change - stated.doubleValue())
                > rules.tolerance() * Math.abs(change) + NOISE) {
            fail(
                    Check.SIGNIFICANCE,
                    -1,
                    String.format(
                            "「%s」的变化写为 %.6g，按本期和对比期计算为 %.6g",
                            e.title(), stated.doubleValue(), change));
        }
        double threshold = t.points() ? rules.pointThreshold() : rules.ratioThreshold();
        totals.put(t.metric(), new Total(current, previous, Math.abs(change) >= threshold));
    }

    private void breakdown(Shape.Breakdown b) {
        Evidence e = evidence.get(b.evidenceId());
        if (e == null || e.rows().isEmpty()) {
            return;
        }
        if (!b.summable() && states(e, SHARE)) {
            fail(Check.SUMMABLE, -1, "「" + e.title() + "」的各取值不能相加，不应计算贡献度");
        }
        if (e.rows().stream().anyMatch(r -> Cells.of(r) == null)) {
            insufficient(Check.CONTRIBUTION, -1, "「" + e.title() + "」缺少本期、对比期或变化量，无法核对");
            return;
        }
        boolean complete = covered(b, e);
        Total total = totals.get(b.metric());
        if (b.summable() && total != null) {
            closes(e, total.cells(), complete);
        }
        if (b.summable()) {
            shares(e, total == null ? sum(e) : total.cells());
        }
        largest(b, e);
    }

    /** 证据表有这一列，或结论引用了这一列。 */
    private boolean states(Evidence e, String column) {
        return e.columns().contains(column)
                || input.report().claims().stream()
                        .flatMap(c -> c.figures().stream())
                        .anyMatch(f -> f.evidenceId().equals(e.id()) && f.column().equals(column));
    }

    private boolean covered(Shape.Breakdown b, Evidence e) {
        boolean complete = true;
        if (b.values() > e.rows().size()) {
            insufficient(
                    Check.COVERAGE,
                    -1,
                    "「" + e.title() + "」共 " + b.values() + " 个取值，只列出 " + e.rows().size() + " 个");
            complete = false;
        }
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> row : e.rows()) {
            String value = String.valueOf(row.get(b.column()));
            if (!seen.add(value)) {
                if (b.masked()) {
                    insufficient(
                            Check.COVERAGE, -1, "「" + e.title() + "」的取值已脱敏，「" + value + "」不能区分");
                } else {
                    fail(Check.COVERAGE, -1, "「" + e.title() + "」中「" + value + "」出现多次，拆解有重叠");
                }
                return complete;
            }
        }
        return complete;
    }

    /** 各取值分别合计后与总数比较。已知没有列全时不重复报告。 */
    private void closes(Evidence e, Cells total, boolean complete) {
        String gap = complete ? gap(sum(e), total) : null;
        if (gap != null) {
            fail(Check.CLOSURE, -1, "「" + e.title() + "」的" + gap);
        }
    }

    /** 合计与总数差在哪里，一致时为空。 */
    private @Nullable String gap(Cells sum, Cells total) {
        if (!near(sum.current(), total.current(), total.current(), total.scale())) {
            return gap("本期", sum.current(), total.current());
        }
        if (!near(sum.previous(), total.previous(), total.previous(), total.scale())) {
            return gap("对比期", sum.previous(), total.previous());
        }
        // 总量差 0.5% 可能占到变化量的很大一部分，变化量单独按自身大小比较。
        return near(sum.delta(), total.delta(), total.delta(), total.scale())
                ? null
                : gap("变化", sum.delta(), total.delta());
    }

    private static String gap(String what, double sum, double total) {
        return String.format(
                "%s合计为 %.6g，总数为 %.6g，%s",
                what, sum, total, Math.abs(sum) < Math.abs(total) ? "有遗漏" : "有重叠或多算");
    }

    private boolean near(double a, double b, double relativeTo, double scale) {
        return Math.abs(a - b) <= rules.tolerance() * Math.abs(relativeTo) + NOISE * scale;
    }

    private static Cells sum(Evidence e) {
        double current = 0;
        double previous = 0;
        double delta = 0;
        for (Map<String, Object> row : e.rows()) {
            Cells c = Cells.of(row);
            if (c != null) {
                current += c.current();
                previous += c.previous();
                delta += c.delta();
            }
        }
        return new Cells(current, previous, delta);
    }

    /** 逐行重算变化量和贡献度，每张表只报告第一处错误。 */
    private void shares(Evidence e, Cells total) {
        for (Map<String, Object> row : e.rows()) {
            Cells c = Cells.of(row);
            if (c != null && !near(c.delta(), c.current() - c.previous(), c.delta(), c.scale())) {
                fail(Check.CONTRIBUTION, -1, "「" + e.title() + "」的变化量不等于本期减对比期");
                return;
            }
            if (c != null
                    && row.get(SHARE) instanceof Number share
                    && !shareIs(share.doubleValue(), c.delta(), total)) {
                fail(
                        Check.CONTRIBUTION,
                        -1,
                        String.format(
                                "「%s」的贡献度写为 %.6g，按总变化计算为 %.6g",
                                e.title(), share.doubleValue(), c.delta() / total.delta()));
                return;
            }
        }
    }

    /** 总变化接近 0 时各取值互相抵消，任何占比都没有意义。 */
    private boolean shareIs(double stated, double delta, Cells of) {
        if (Math.abs(of.delta()) <= NOISE * of.scale()) {
            return false;
        }
        double share = delta / of.delta();
        return Math.abs(stated - share) <= rules.tolerance() * Math.abs(share) + 1e-6;
    }

    /** 结论里写的取值必须是变化最大的一个。不可相加的指标没有总方向，取两端之一即可。 */
    private void largest(Shape.Breakdown b, Evidence e) {
        double max = Double.NEGATIVE_INFINITY;
        double min = Double.POSITIVE_INFINITY;
        double scale = 1;
        for (Map<String, Object> row : e.rows()) {
            Cells c = Cells.of(row);
            if (c != null) {
                max = Math.max(max, c.delta());
                min = Math.min(min, c.delta());
                scale = Math.max(scale, c.scale());
            }
        }
        Total total = totals.get(b.metric());
        double sum = total == null ? sum(e).delta() : total.delta();
        List<Claim> claims = input.report().claims();
        for (int i = 0; i < claims.size(); i++) {
            String value = cited(claims.get(i), b);
            Cells c = value == null ? null : cells(e, b.column(), value);
            if (c == null) {
                continue;
            }
            boolean top = near(c.delta(), max, max, scale);
            boolean bottom = near(c.delta(), min, min, scale);
            if (b.summable() ? !(sum < 0 ? bottom : top) : !top && !bottom) {
                fail(Check.CONTRIBUTION, i, "「" + e.title() + "」中变化最大的不是「" + value + "」");
            }
        }
    }

    /** 结论引用了拆解表里的哪个取值。 */
    private static @Nullable String cited(Claim claim, Shape.Breakdown b) {
        return claim.figures().stream()
                .filter(f -> f.evidenceId().equals(b.evidenceId()))
                .filter(f -> DELTA.equals(f.column()) || SHARE.equals(f.column()))
                .map(f -> f.rowMatch().get(b.column()))
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .findFirst()
                .orElse(null);
    }

    private static @Nullable Cells cells(Evidence e, String column, String value) {
        return e.rows().stream()
                .filter(r -> value.equals(String.valueOf(r.get(column))))
                .findFirst()
                .map(Cells::of)
                .orElse(null);
    }

    private void path(Shape.Path p) {
        Evidence e = evidence.get(p.evidenceId());
        if (e == null) {
            return;
        }
        if (input.shapes().stream()
                .anyMatch(s ->
                        s instanceof Shape.Breakdown b
                                && b.metric().equals(p.metric())
                                && !b.summable())) {
            fail(Check.SUMMABLE, -1, "该指标的各取值不能相加，不应逐层定位");
            return;
        }
        Total total = totals.get(p.metric());
        if (total == null) {
            insufficient(Check.LAYERS, -1, "缺少总变化，无法核对逐层定位");
            return;
        }
        if (!total.significant()) {
            fail(Check.SIGNIFICANCE, -1, "总变化不显著，不应逐层定位");
            return;
        }
        String problem = layers(p, e, total);
        if (problem != null) {
            fail(Check.LAYERS, -1, problem);
            return;
        }
        Map<String, Object> last = e.rows().getLast();
        Cells end = Objects.requireNonNull(Cells.of(last));
        if (!(last.get(OVERALL) instanceof Number overall) || !statesOverall(e, last)) {
            insufficient(Check.LAYERS, -1, "逐层定位没有写明最终取值占全部变化的比例");
        } else if (!shareIs(overall.doubleValue(), end.delta(), total.cells())) {
            fail(Check.LAYERS, -1, "逐层定位写明的占全部变化的比例不正确");
        }
        partial |= end.delta() / total.delta() < ReviewRules.CONCENTRATED;
    }

    private boolean statesOverall(Evidence e, Map<String, Object> last) {
        return input.report().claims().stream()
                .flatMap(c -> c.figures().stream())
                .anyMatch(f ->
                        f.evidenceId().equals(e.id())
                                && OVERALL.equals(f.column())
                                && String.valueOf(last.get("layer"))
                                        .equals(String.valueOf(f.rowMatch().get("layer"))));
    }

    /** 逐层核对，返回第一处问题。 */
    private @Nullable String layers(Shape.Path p, Evidence e, Total total) {
        int depth = p.layers().size();
        if (depth == 0 || depth != e.rows().size() || depth > ReviewRules.MAX_LAYERS) {
            return "逐层定位的层数不正确";
        }
        if (p.layers().stream().map(Shape.Layer::dimension).distinct().count() != depth) {
            return "逐层定位重复使用了同一个维度";
        }
        Cells parent = total.cells();
        for (int i = 0; i < depth; i++) {
            Shape.Layer layer = p.layers().get(i);
            Map<String, Object> row = e.rows().get(i);
            String value = String.valueOf(row.get("value"));
            String at = "逐层定位第 " + (i + 1) + " 层「" + value + "」";
            Cells stated = Cells.of(row);
            Evidence siblings = evidence.get(layer.siblings());
            Cells found = siblings == null ? null : cells(siblings, layer.column(), value);
            if (stated == null || siblings == null || found == null) {
                return at + "没有对应的拆解结果";
            }
            if (gap(stated, found) != null) {
                return at + "与拆解结果不一致";
            }
            String problem = i == 0 ? null : continued(siblings, parent);
            if (problem == null) {
                problem = share(p, i, siblings, found, parent, row.get(SHARE));
            }
            if (problem != null) {
                return at + problem;
            }
            parent = found;
        }
        return null;
    }

    /** 第二层起，上一层自身要变化显著，拆解合计要等于上一层。第一层就是某个维度的拆解，合计已经核对过。 */
    private @Nullable String continued(Evidence siblings, Cells parent) {
        if (!moved(parent)) {
            return "的上一层变化不显著，不应继续拆解";
        }
        return gap(sum(siblings), parent) == null ? null : "所在的拆解合计与上一层不符，有遗漏或重叠";
    }

    /** 核对这一层占上一层变化的比例，以及取值选得对不对。 */
    private @Nullable String share(
            Shape.Path p,
            int i,
            Evidence siblings,
            Cells found,
            Cells parent,
            @Nullable Object stated) {
        if (!(stated instanceof Number share)
                || !shareIs(share.doubleValue(), found.delta(), parent)) {
            return "的占比不正确";
        }
        double actual = found.delta() / parent.delta();
        if (i > 0 && actual < ReviewRules.CONCENTRATED - rules.tolerance()) {
            return "占上一层变化不到一半，不应继续拆解";
        }
        if (best(siblings, p.layers().get(i).column(), parent) > actual + rules.tolerance()) {
            return "不是这一层变化最大的取值";
        }
        return i == 0 && best(p.metric(), parent) > actual + rules.tolerance()
                ? "不是各维度中变化最集中的取值"
                : null;
    }

    private boolean moved(Cells c) {
        return c.previous() == 0
                ? c.current() != 0
                : Math.abs(c.delta() / c.previous()) >= rules.ratioThreshold();
    }

    /** 能作为定位结果的取值中，占比最大的是多少。空值不能再作为筛选条件，不参与定位。 */
    private static double best(Evidence e, String column, Cells parent) {
        double best = Double.NEGATIVE_INFINITY;
        for (Map<String, Object> row : e.rows()) {
            Cells c = Cells.of(row);
            if (c != null && usable(row.get(column))) {
                best = Math.max(best, c.delta() / parent.delta());
            }
        }
        return best;
    }

    /** 各维度的首位取值中，占比最大的是多少。首位是空值或已脱敏的维度不能作为起点。 */
    private double best(String metric, Cells total) {
        double best = Double.NEGATIVE_INFINITY;
        for (Shape s : input.shapes()) {
            Evidence e = evidence.get(s.evidenceId());
            if (!(s instanceof Shape.Breakdown b)
                    || !b.metric().equals(metric)
                    || b.masked()
                    || e == null) {
                continue;
            }
            double share = Double.NEGATIVE_INFINITY;
            boolean usable = false;
            for (Map<String, Object> row : e.rows()) {
                Cells c = Cells.of(row);
                if (c != null && c.delta() / total.delta() > share) {
                    share = c.delta() / total.delta();
                    usable = usable(row.get(b.column()));
                }
            }
            if (usable) {
                best = Math.max(best, share);
            }
        }
        return best;
    }

    private static boolean usable(@Nullable Object value) {
        return value != null && !"null".equals(value) && !String.valueOf(value).isBlank();
    }

    private void cause(Cause cause) {
        Evidence events = evidence.get(cause.evidenceId());
        Map<String, Object> event =
                events == null
                        ? null
                        : events.rows().stream()
                                .filter(r -> cause.eventId().equals(String.valueOf(r.get("id"))))
                                .findFirst()
                                .orElse(null);
        if (event == null) {
            fail(Check.CAUSE, cause.claim(), "主要原因引用的事件不在证据里");
            return;
        }
        String name = "主要原因「" + event.get("name") + "」";
        Total total = totals.get(cause.metric());
        if (total == null) {
            insufficient(Check.CAUSE, cause.claim(), name + "缺少总变化，无法核对");
            return;
        }
        if (!total.significant()) {
            fail(Check.SIGNIFICANCE, cause.claim(), "总变化不显著，不应写主要原因");
            return;
        }
        if (!"incident".equals(event.get("type")) || total.delta() >= 0) {
            fail(Check.CAUSE, cause.claim(), name + "不能解释这个方向的变化");
            return;
        }
        if (!(event.get("scope") instanceof Map<?, ?> scope) || scope.isEmpty()) {
            insufficient(Check.CAUSE, cause.claim(), name + "没有写明影响范围");
            return;
        }
        Map<String, List<String>> located = located(cause.metric());
        boolean unknown = false;
        for (Map.Entry<?, ?> s : scope.entrySet()) {
            List<String> found = located.get(String.valueOf(s.getKey()));
            List<String> scoped =
                    s.getValue() instanceof List<?> l
                            ? l.stream().map(String::valueOf).toList()
                            : List.of();
            if (found == null) {
                unknown = true;
            } else if (found.stream().noneMatch(scoped::contains)) {
                fail(
                        Check.CAUSE,
                        cause.claim(),
                        name
                                + "影响的是「"
                                + String.join("、", scoped)
                                + "」，变化出现在「"
                                + String.join("、", found)
                                + "」");
                return;
            }
        }
        if (unknown) {
            insufficient(Check.CAUSE, cause.claim(), name + "的范围包含没有拆解过的维度");
        }
    }

    /** 变化出现在哪些取值。逐层定位比单个维度的首位取值更细，两者不同时以逐层定位为准。 */
    private Map<String, List<String>> located(String metric) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Shape s : input.shapes()) {
            if (s instanceof Shape.Breakdown b && b.metric().equals(metric) && !b.masked()) {
                input.report().claims().stream()
                        .map(c -> cited(c, b))
                        .filter(Objects::nonNull)
                        .findFirst()
                        .ifPresent(v -> out.put(b.dimension(), List.of(v)));
            }
        }
        for (Shape s : input.shapes()) {
            Evidence e = evidence.get(s.evidenceId());
            if (s instanceof Shape.Path p && p.metric().equals(metric) && e != null) {
                for (int i = 0; i < Math.min(p.layers().size(), e.rows().size()); i++) {
                    out.put(
                            p.layers().get(i).dimension(),
                            List.of(String.valueOf(e.rows().get(i).get("value"))));
                }
            }
        }
        input.fixed().forEach(out::putIfAbsent);
        return out;
    }
}

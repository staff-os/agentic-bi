package io.staffos.review;

import io.staffos.review.ReviewResult.Credibility;
import io.staffos.review.ReviewResult.Issue;
import io.staffos.review.ReviewResult.Verdict;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Checks a report against its own evidence, with no access to how it was produced.
 *
 * <ul>
 *   <li>Every figure must match its evidence cell within a relative tolerance.
 *   <li>A fact that states numbers must back them with figures.
 *   <li>An inference must cite at least one piece of evidence.
 *   <li>Unverified evidence caps credibility at medium.
 *   <li>Dated evidence must cover the dates asked for, or at least the same dates throughout.
 * </ul>
 *
 * <p>给出 {@link ReviewInput} 时还核对归因逻辑，见 {@link Structure.Check}。
 */
public final class ReviewAgent {
    private static final Pattern NUMBER = Pattern.compile("\\d+(\\.\\d+)?\\s*(%|万|亿|元)?");
    private final ReviewRules rules;

    public ReviewAgent(ReviewRules rules) {
        this.rules = rules;
    }

    public ReviewAgent() {
        this(ReviewRules.DEFAULTS);
    }

    /** Reviews a report whose question did not say which dates it is about. */
    public ReviewResult review(AnalysisReport report) {
        return review(report, null);
    }

    /**
     * Reviews a report.
     *
     * @param asked the dates the question asked for, or null when it named none
     */
    public ReviewResult review(AnalysisReport report, @Nullable Period asked) {
        return review(report, asked, Structure.CLEAN);
    }

    /** 审查报告，并核对归因逻辑。 */
    public ReviewResult review(ReviewInput input) {
        return review(input.report(), input.asked(), structure(input));
    }

    /** 只核对归因逻辑，供影子模式比较。 */
    public Structure structure(ReviewInput input) {
        return StructureReview.check(rules, input);
    }

    private ReviewResult review(
            AnalysisReport report, @Nullable Period asked, Structure structure) {
        Map<String, Evidence> evidence = new HashMap<>();
        report.evidence().forEach(e -> evidence.put(e.id(), e));
        List<Issue> issues = new ArrayList<>();
        int checked = 0;
        boolean unverified = false;
        if (report.claims().isEmpty()) {
            issues.add(new Issue(-1, Verdict.INSUFFICIENT_EVIDENCE, "报告没有任何结论"));
        }
        issues.addAll(dates(report.evidence(), asked));
        for (int i = 0; i < report.claims().size(); i++) {
            Claim c = report.claims().get(i);
            for (Figure f : c.figures()) {
                checked++;
                Evidence e = evidence.get(f.evidenceId());
                if (e == null) {
                    issues.add(
                            new Issue(
                                    i,
                                    Verdict.FAIL,
                                    f.label() + " 引用的证据 " + f.evidenceId() + " 不存在"));
                    continue;
                }
                unverified |= e.unverified();
                String problem = check(f, e);
                if (problem != null) {
                    issues.add(new Issue(i, Verdict.FAIL, problem));
                }
            }
            for (String id : c.evidenceIds()) {
                Evidence e = evidence.get(id);
                if (e == null) {
                    issues.add(new Issue(i, Verdict.FAIL, "引用的证据 " + id + " 不存在"));
                } else {
                    unverified |= e.unverified();
                }
            }
            if (c.kind() == Claim.Kind.FACT
                    && c.figures().isEmpty()
                    && NUMBER.matcher(c.text()).find()) {
                issues.add(new Issue(i, Verdict.INSUFFICIENT_EVIDENCE, "事实陈述中的数字没有对应证据"));
            }
            if (c.kind() == Claim.Kind.INFERENCE
                    && c.figures().isEmpty()
                    && c.evidenceIds().isEmpty()) {
                issues.add(new Issue(i, Verdict.INSUFFICIENT_EVIDENCE, "推断没有引用任何证据"));
            }
        }
        structure.findings().forEach(f -> issues.add(f.issue()));
        Verdict verdict = Verdict.PASS;
        for (Issue issue : issues) {
            if (issue.severity() == Verdict.FAIL) {
                verdict = Verdict.FAIL;
                break;
            }
            verdict = Verdict.INSUFFICIENT_EVIDENCE;
        }
        Credibility credibility =
                switch (verdict) {
                    case FAIL -> Credibility.LOW;
                    case INSUFFICIENT_EVIDENCE -> Credibility.MEDIUM;
                    case PASS ->
                            unverified || structure.partial()
                                    ? Credibility.MEDIUM
                                    : Credibility.HIGH;
                };
        return new ReviewResult(verdict, credibility, issues, checked);
    }

    /** 数字与证据一致，也可能是另一段时间的数字，所以日期要单独核对。 */
    private static List<Issue> dates(List<Evidence> evidence, @Nullable Period asked) {
        List<Issue> issues = new ArrayList<>();
        Evidence first = null;
        for (Evidence e : evidence) {
            Period p = e.period();
            if (p == null) {
                continue;
            }
            if (asked != null && !asked.equals(p)) {
                issues.add(
                        new Issue(
                                -1,
                                Verdict.FAIL,
                                "「" + e.title() + "」统计的是 " + p + "，问题要求 " + asked));
            } else if (asked == null && first == null) {
                first = e;
            } else if (asked == null && !p.equals(first.period())) {
                issues.add(
                        new Issue(
                                -1,
                                Verdict.FAIL,
                                "证据的时间范围不一致：「"
                                        + first.title()
                                        + "」为 "
                                        + first.period()
                                        + "，「"
                                        + e.title()
                                        + "」为 "
                                        + p));
            }
        }
        return issues;
    }

    private String check(Figure f, Evidence e) {
        List<Map<String, Object>> rows =
                e.rows().stream().filter(r -> matches(r, f.rowMatch())).toList();
        if (rows.isEmpty()) {
            return f.label() + "：证据 " + e.id() + " 中没有匹配 " + f.rowMatch() + " 的行";
        }
        if (rows.size() > 1) {
            return f.label() + "：证据 " + e.id() + " 中匹配 " + f.rowMatch() + " 的行不唯一";
        }
        Object cell = rows.get(0).get(f.column());
        if (!(cell instanceof Number n)) {
            return f.label() + "：证据 " + e.id() + " 的列 " + f.column() + " 不是数值";
        }
        double actual = n.doubleValue();
        double scale = Math.max(Math.abs(actual), 1e-9);
        if (Math.abs(actual - f.value()) / scale > rules.tolerance()
                && Math.abs(actual - f.value()) > 1e-9) {
            return String.format("%s：报告写 %.6g，证据为 %.6g", f.label(), f.value(), actual);
        }
        return null;
    }

    private static boolean matches(Map<String, Object> row, Map<String, Object> match) {
        for (Map.Entry<String, Object> m : match.entrySet()) {
            if (!Objects.equals(
                    String.valueOf(row.get(m.getKey())), String.valueOf(m.getValue()))) {
                return false;
            }
        }
        return true;
    }
}

package io.staffos.datasource.jdbc;

import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleBranch;
import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleGroup;
import io.staffos.datasource.jdbc.ExtractedSqlRules.FilterRuleCandidate;
import io.staffos.datasource.jdbc.ExtractedSqlRules.JoinRuleCandidate;
import io.staffos.datasource.jdbc.ExtractedSqlRules.MetricFormulaCandidate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.apache.calcite.sql.SqlNode;
import org.jspecify.annotations.Nullable;

/**
 * Three-gate anti-hallucination validator for extracted SQL rules:
 *
 * <ol>
 *   <li><b>Gate 1 (Canonical Fingerprint)</b>: verifies normalized SQL fingerprints match.
 *   <li><b>Gate 2 (AST Backtrack)</b>: verifies every rule fingerprint resolves to an actual node
 *       in the source SQL AST index.
 *   <li><b>Gate 3 (Schema &amp; Expression Format)</b>: verifies completeness, sequential branch
 *       ordering, and optional target-layer expression compatibility.
 * </ol>
 */
public final class RuleValidationGate {

    private RuleValidationGate() {}

    public record RejectedRule(String kind, String target, String gate, String reason) {}

    public record ValidationReport(ExtractedSqlRules accepted, List<RejectedRule> rejected) {
        public boolean allPassed() {
            return rejected.isEmpty();
        }
    }

    /** Validates candidate rules against the real source extraction index. */
    public static ValidationReport validate(
            ExtractedSqlRules candidates,
            Map<String, SqlNode> sourceNodeIndex,
            @Nullable Predicate<CaseRuleGroup> expressionValidator) {
        List<RejectedRule> rejected = new ArrayList<>();
        List<CaseRuleGroup> validCases =
                validateCaseGroups(
                        candidates.caseGroups(), sourceNodeIndex, expressionValidator, rejected);
        List<FilterRuleCandidate> validFilters =
                validateFilters(candidates.filters(), sourceNodeIndex, rejected);
        List<JoinRuleCandidate> validJoins =
                validateJoins(candidates.joins(), sourceNodeIndex, rejected);
        List<MetricFormulaCandidate> validMetrics =
                validateMetrics(candidates.metricFormulas(), sourceNodeIndex, rejected);

        ExtractedSqlRules accepted =
                new ExtractedSqlRules(
                        candidates.sourceSqlHash(),
                        validCases,
                        validFilters,
                        validJoins,
                        validMetrics,
                        candidates.skippedReasons());
        return new ValidationReport(accepted, List.copyOf(rejected));
    }

    private static List<CaseRuleGroup> validateCaseGroups(
            List<CaseRuleGroup> groups,
            Map<String, SqlNode> sourceNodeIndex,
            @Nullable Predicate<CaseRuleGroup> expressionValidator,
            List<RejectedRule> rejected) {
        List<CaseRuleGroup> out = new ArrayList<>();
        for (CaseRuleGroup group : groups) {
            if (!sourceNodeIndex.containsKey(group.nodeFingerprint())) {
                rejected.add(
                        new RejectedRule(
                                "CASE_GROUP",
                                group.targetAlias(),
                                "GATE_2_AST_BACKTRACK",
                                "源 SQL 中不存在对应 CASE 节点"));
                continue;
            }
            if (group.targetAlias().isBlank() || group.branches().isEmpty()) {
                rejected.add(
                        new RejectedRule(
                                "CASE_GROUP", group.targetAlias(), "GATE_3_FORMAT", "缺少目标别名或有效分支"));
                continue;
            }
            if (!validateBranches(group, sourceNodeIndex, rejected)) {
                continue;
            }
            if (expressionValidator != null && !expressionValidator.test(group)) {
                rejected.add(
                        new RejectedRule(
                                "CASE_GROUP",
                                group.targetAlias(),
                                "GATE_3_EXPRESSION",
                                "表达式未通过目标计算引擎类型或安全函数校验"));
                continue;
            }
            out.add(group);
        }
        return out;
    }

    private static boolean validateBranches(
            CaseRuleGroup group,
            Map<String, SqlNode> sourceNodeIndex,
            List<RejectedRule> rejected) {
        int expectedOrder = 1;
        for (CaseRuleBranch branch : group.branches()) {
            String target = group.targetAlias() + "#" + branch.branchOrder();
            if (branch.branchOrder() != expectedOrder++
                    || branch.conditionSql().isBlank()
                    || branch.actionSql().isBlank()) {
                rejected.add(
                        new RejectedRule(
                                "CASE_BRANCH", target, "GATE_3_FORMAT", "分支序号不连续或条件/动作为空"));
                return false;
            }
            String recomputed =
                    QueryRuleExtractor.fingerprintText(
                            branch.conditionSql() + " => " + branch.actionSql());
            if (!recomputed.equals(branch.branchFingerprint())) {
                rejected.add(
                        new RejectedRule(
                                "CASE_BRANCH", target, "GATE_1_FINGERPRINT", "归一化指纹不匹配，疑似被改写"));
                return false;
            }
            if (!sourceNodeIndex.containsKey(branch.branchFingerprint())) {
                rejected.add(
                        new RejectedRule(
                                "CASE_BRANCH",
                                target,
                                "GATE_2_AST_BACKTRACK",
                                "分支在源 SQL 中无落脚点，疑似幻觉"));
                return false;
            }
        }
        return true;
    }

    private static List<FilterRuleCandidate> validateFilters(
            List<FilterRuleCandidate> filters,
            Map<String, SqlNode> sourceNodeIndex,
            List<RejectedRule> rejected) {
        List<FilterRuleCandidate> out = new ArrayList<>();
        for (FilterRuleCandidate filter : filters) {
            if (!sourceNodeIndex.containsKey(filter.nodeFingerprint())) {
                rejected.add(
                        new RejectedRule(
                                "FILTER",
                                filter.columnName(),
                                "GATE_2_AST_BACKTRACK",
                                "源 SQL 中不存在对应 WHERE 谓词"));
            } else if (filter.columnName().isBlank() || filter.operator().isBlank()) {
                rejected.add(
                        new RejectedRule(
                                "FILTER", filter.columnName(), "GATE_3_FORMAT", "过滤列或运算符为空"));
            } else {
                out.add(filter);
            }
        }
        return out;
    }

    private static List<JoinRuleCandidate> validateJoins(
            List<JoinRuleCandidate> joins,
            Map<String, SqlNode> sourceNodeIndex,
            List<RejectedRule> rejected) {
        List<JoinRuleCandidate> out = new ArrayList<>();
        for (JoinRuleCandidate join : joins) {
            String target = join.leftTable() + "->" + join.rightTable();
            if (!sourceNodeIndex.containsKey(join.nodeFingerprint())) {
                rejected.add(
                        new RejectedRule(
                                "JOIN", target, "GATE_2_AST_BACKTRACK", "源 SQL 中不存在对应 JOIN 条件"));
            } else if (join.leftColumns().isEmpty()
                    || join.leftColumns().size() != join.rightColumns().size()) {
                rejected.add(new RejectedRule("JOIN", target, "GATE_3_FORMAT", "关联键不对称或为空"));
            } else {
                out.add(join);
            }
        }
        return out;
    }

    private static List<MetricFormulaCandidate> validateMetrics(
            List<MetricFormulaCandidate> metrics,
            Map<String, SqlNode> sourceNodeIndex,
            List<RejectedRule> rejected) {
        List<MetricFormulaCandidate> out = new ArrayList<>();
        for (MetricFormulaCandidate metric : metrics) {
            if (!sourceNodeIndex.containsKey(metric.nodeFingerprint())) {
                rejected.add(
                        new RejectedRule(
                                "METRIC_FORMULA",
                                metric.targetAlias(),
                                "GATE_2_AST_BACKTRACK",
                                "源 SQL 中不存在对应指标聚合节点"));
            } else if (metric.targetAlias().isBlank() || metric.expressionSql().isBlank()) {
                rejected.add(
                        new RejectedRule(
                                "METRIC_FORMULA",
                                metric.targetAlias(),
                                "GATE_3_FORMAT",
                                "指标别名或表达式为空"));
            } else {
                out.add(metric);
            }
        }
        return out;
    }
}

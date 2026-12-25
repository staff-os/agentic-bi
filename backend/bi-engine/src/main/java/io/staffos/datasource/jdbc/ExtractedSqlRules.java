package io.staffos.datasource.jdbc;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Structured business rules deterministically extracted from a validated read-only SQL statement.
 *
 * <p>Every rule carries a canonical AST {@code nodeFingerprint} so {@link RuleValidationGate} can
 * verify provenance back to the original SQL statement and detect drift when source SQL changes.
 */
public record ExtractedSqlRules(
        String sourceSqlHash,
        List<CaseRuleGroup> caseGroups,
        List<FilterRuleCandidate> filters,
        List<JoinRuleCandidate> joins,
        List<MetricFormulaCandidate> metricFormulas,
        List<String> skippedReasons) {

    public ExtractedSqlRules {
        caseGroups = caseGroups == null ? List.of() : List.copyOf(caseGroups);
        filters = filters == null ? List.of() : List.copyOf(filters);
        joins = joins == null ? List.of() : List.copyOf(joins);
        metricFormulas = metricFormulas == null ? List.of() : List.copyOf(metricFormulas);
        skippedReasons = skippedReasons == null ? List.of() : List.copyOf(skippedReasons);
    }

    public record CaseRuleGroup(
            String targetAlias,
            List<CaseRuleBranch> branches,
            @Nullable String elseActionSql,
            String nodeFingerprint) {
        public CaseRuleGroup {
            branches = branches == null ? List.of() : List.copyOf(branches);
        }
    }

    public record CaseRuleBranch(
            int branchOrder, String conditionSql, String actionSql, String branchFingerprint) {}

    public record FilterRuleCandidate(
            String tableAlias,
            String columnName,
            String operator,
            List<String> values,
            String nodeFingerprint) {
        public FilterRuleCandidate {
            values = values == null ? List.of() : List.copyOf(values);
        }
    }

    public record JoinRuleCandidate(
            String leftTable,
            String rightTable,
            List<String> leftColumns,
            List<String> rightColumns,
            String joinType,
            String nodeFingerprint) {
        public JoinRuleCandidate {
            leftColumns = leftColumns == null ? List.of() : List.copyOf(leftColumns);
            rightColumns = rightColumns == null ? List.of() : List.copyOf(rightColumns);
        }
    }

    public record MetricFormulaCandidate(
            String targetAlias,
            String aggregation,
            String expressionSql,
            @Nullable String denominatorSql,
            List<String> inlineFilterFingerprints,
            String nodeFingerprint) {
        public MetricFormulaCandidate {
            inlineFilterFingerprints =
                    inlineFilterFingerprints == null
                            ? List.of()
                            : List.copyOf(inlineFilterFingerprints);
        }
    }
}

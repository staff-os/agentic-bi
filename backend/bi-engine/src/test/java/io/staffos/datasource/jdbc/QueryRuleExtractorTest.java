package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleBranch;
import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleGroup;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueryRuleExtractorTest {

    private static final List<TableMeta> TABLES =
            List.of(
                    new TableMeta("public", "dwd_trade_order", "TABLE", "交易明细", List.of()),
                    new TableMeta("public", "dim_shop", "TABLE", "店铺维表", List.of()));

    private static final String SAMPLE_SQL =
            """
            SELECT
              CASE
                WHEN s.shop_name IN ('旗舰店', '官方店') THEN '品牌直营'
                WHEN s.shop_type = 2 THEN '专卖店'
                ELSE '普通店'
              END AS shop_category,
              SUM(o.pay_amount) AS gmv,
              SUM(o.refund_amount) / NULLIF(SUM(o.pay_amount), 0) AS refund_rate,
              COUNT(DISTINCT o.buyer_id) AS buyer_count
            FROM dwd_trade_order o
            LEFT JOIN dim_shop s ON o.shop_id = s.id AND o.tenant_id = s.tenant_id
            WHERE o.is_test = 0
              AND o.order_status <> 'CANCELLED'
              AND o.ds = '2026-12-15'
            GROUP BY 1
            """;

    @Test
    void extractsCaseGroupsFiltersJoinsAndMetricFormulasAndPassesAllThreeGates() {
        var extracted = QueryRuleExtractor.extract(SAMPLE_SQL, TABLES, null);
        var rules = extracted.rules();

        assertThat(rules.sourceSqlHash()).hasSize(16);
        assertThat(rules.caseGroups()).hasSize(1);
        CaseRuleGroup group = rules.caseGroups().getFirst();
        assertThat(group.targetAlias()).isEqualTo("shop_category");
        assertThat(group.branches()).hasSize(2);
        assertThat(group.branches().get(0).branchOrder()).isEqualTo(1);
        assertThat(group.branches().get(1).branchOrder()).isEqualTo(2);
        assertThat(group.elseActionSql()).contains("普通店");

        assertThat(rules.joins()).hasSize(1);
        assertThat(rules.joins().getFirst().leftTable()).isEqualTo("dwd_trade_order");
        assertThat(rules.joins().getFirst().rightTable()).isEqualTo("dim_shop");
        assertThat(rules.joins().getFirst().leftColumns()).containsExactly("shop_id", "tenant_id");
        assertThat(rules.joins().getFirst().rightColumns()).containsExactly("id", "tenant_id");

        // Partition filter ds='2026-12-15' is skipped; business filters are kept.
        assertThat(rules.filters())
                .extracting(ExtractedSqlRules.FilterRuleCandidate::columnName)
                .containsExactlyInAnyOrder("is_test", "order_status");

        assertThat(rules.metricFormulas())
                .extracting(
                        ExtractedSqlRules.MetricFormulaCandidate::targetAlias,
                        ExtractedSqlRules.MetricFormulaCandidate::aggregation)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("gmv", "SUM"),
                        org.assertj.core.groups.Tuple.tuple("refund_rate", "RATIO"),
                        org.assertj.core.groups.Tuple.tuple("buyer_count", "COUNT_DISTINCT"));

        var report = RuleValidationGate.validate(rules, extracted.nodeIndex(), null);
        assertThat(report.allPassed()).isTrue();
        assertThat(report.accepted().caseGroups()).hasSize(1);
        assertThat(report.accepted().filters()).hasSize(2);
        assertThat(report.accepted().joins()).hasSize(1);
        assertThat(report.accepted().metricFormulas()).hasSize(3);
    }

    @Test
    void threeGateValidatorRejectsTamperedFingerprintsHallucinatedNodesAndBadExpression() {
        var extracted = QueryRuleExtractor.extract(SAMPLE_SQL, TABLES, null);
        var original = extracted.rules().caseGroups().getFirst();

        // Gate 1: tampered branch condition without matching fingerprint.
        CaseRuleBranch tampered =
                new CaseRuleBranch(
                        1,
                        "s.shop_name = '编造的店'",
                        original.branches().getFirst().actionSql(),
                        original.branches().getFirst().branchFingerprint());
        CaseRuleGroup tamperedGroup =
                new CaseRuleGroup(
                        original.targetAlias(),
                        List.of(tampered),
                        original.elseActionSql(),
                        original.nodeFingerprint());

        // Gate 2: hallucinated CASE node not in source AST index.
        CaseRuleGroup hallucinatedGroup =
                new CaseRuleGroup("fake_col", original.branches(), null, "0000000000000000");

        ExtractedSqlRules forged =
                new ExtractedSqlRules(
                        extracted.rules().sourceSqlHash(),
                        List.of(tamperedGroup, hallucinatedGroup),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        var report = RuleValidationGate.validate(forged, extracted.nodeIndex(), null);
        assertThat(report.allPassed()).isFalse();
        assertThat(report.accepted().caseGroups()).isEmpty();
        assertThat(report.rejected())
                .extracting(RuleValidationGate.RejectedRule::gate)
                .containsExactlyInAnyOrder("GATE_1_FINGERPRINT", "GATE_2_AST_BACKTRACK");

        // Gate 3: expression validator rejects incompatible expression.
        var gate3Report =
                RuleValidationGate.validate(extracted.rules(), extracted.nodeIndex(), g -> false);
        assertThat(gate3Report.accepted().caseGroups()).isEmpty();
        assertThat(gate3Report.rejected())
                .extracting(RuleValidationGate.RejectedRule::gate)
                .contains("GATE_3_EXPRESSION");
    }

    @Test
    void canonicalizationNormalizesWhitespaceAndCasing() {
        String a = QueryRuleExtractor.fingerprintText("shop_name   in ('A', 'B')");
        String b = QueryRuleExtractor.fingerprintText("SHOP_NAME IN ('A', 'B')");
        assertThat(a).isEqualTo(b);
    }
}

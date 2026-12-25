package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.app.intelligence.OntologyEnrichmentService;
import io.staffos.app.store.RuleProvenanceStore;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.FieldValueProfile;
import io.staffos.modeling.DatasetRecord;
import io.staffos.modeling.ModelingService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQueryDifference;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.RuleProvenance;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@ActiveProfiles({"dev", "test"})
@TestPropertySource(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:ontologyEnrichmentTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
      "BI_PGVECTOR_ENABLED=false",
      "BI_NEO4J_URL="
    })
class OntologyEnrichmentApiTest {

  @Autowired OntologyEnrichmentService enrichment;
  @Autowired ModelingService modeling;
  @Autowired DataSourceService dataSources;
  @Autowired RuleProvenanceStore provenanceStore;

  @Test
  void extractsValidatedRulesAndRejectsUnsyncedTables() {
    Scope sam = DemoModel.steward("sam");
    dataSources.sync("*", "warehouse");
    var created =
        modeling.create(
            sam.tenant(),
            sam.userId(),
            new ModelingService.CreateRequest(
                "ds_rule_extract_demo", "规则抽取演示", null, "trade", "warehouse", "fct_traffic_di"));

    String referenceSql =
        """
        SELECT
          CASE
            WHEN f.channel = '直播' THEN '内容电商'
            ELSE '货架电商'
          END AS channel_group,
          SUM(f.page_view) AS total_pv
        FROM fct_traffic_di f
        WHERE f.channel <> '测试渠道'
        GROUP BY 1
        """;

    var response =
        enrichment.suggestRules(
            sam,
            created.key(),
            new OntologyEnrichmentService.RuleSuggestionRequest(referenceSql, "prod_traffic_v1"));

    assertThat(response.rejected()).isEmpty();
    assertThat(response.rules().caseGroups()).hasSize(1);
    assertThat(response.rules().caseGroups().getFirst().targetAlias()).isEqualTo("channel_group");
    assertThat(response.rules().filters())
        .extracting(f -> f.columnName())
        .containsExactly("channel");
    assertThat(response.rules().metricFormulas())
        .extracting(m -> m.targetAlias())
        .containsExactly("total_pv");

    // Adopt selected CASE rule into draft and persist provenance, then detect drift on SQL change.
    var adopted =
        enrichment.adoptRules(
            sam,
            created.key(),
            new OntologyEnrichmentService.AdoptRulesRequest(
                created.draft(), referenceSql, "prod_traffic_v1", List.of("channel_group")));
    assertThat(adopted.adoptedFields()).containsExactly("channel_group");
    assertThat(adopted.draft().field("channel_group"))
        .isPresent()
        .get()
        .satisfies(f -> {
          assertThat(f.calculated()).isTrue();
          assertThat(f.calc().expression())
              .isEqualTo("CASE WHEN [channel] = '直播' THEN '内容电商' ELSE '货架电商' END");
          assertThat(f.dimension()).isEqualTo("channel_group");
        });

    // 采纳结果能在数据源上算出取值，并能直接发布。
    var checked =
        modeling
            .calculated()
            .check(
                sam.tenant(),
                created.key(),
                adopted.draft(),
                adopted.draft().field("channel_group").orElseThrow(),
                sam);
    assertThat(checked.issues()).isEmpty();
    assertThat(checked.samples()).containsExactlyInAnyOrder("内容电商", "货架电商");
    var saved =
        modeling.save(
            sam.tenant(), sam.userId(), created.key(), adopted.draft(), created.version());
    assertThat(modeling.validate(sam.tenant(), created.key(), null).issues())
        .noneMatch(i -> i.blocking());
    modeling.publish(sam.tenant(), sam.userId(), created.key(), saved.version());

    var noDrift = enrichment.checkRuleDrift(sam, created.key(), referenceSql);
    assertThat(noDrift.trackedRules()).isEqualTo(1);
    assertThat(noDrift.hasDrift()).isFalse();

    String changedSql = referenceSql.replace("内容电商", "直播电商");
    var drifted = enrichment.checkRuleDrift(sam, created.key(), changedSql);
    assertThat(drifted.hasDrift()).isTrue();
    assertThat(drifted.driftedRules())
        .singleElement()
        .satisfies(d -> {
          assertThat(d.fieldKey()).isEqualTo("channel_group");
          assertThat(d.recordedSqlHash()).isEqualTo(adopted.sourceSqlHash());
          assertThat(d.currentSqlHash()).isNotEqualTo(d.recordedSqlHash());
        });

    // Unsynced table must be rejected by SqlDatasetInspector before extraction.
    assertThatThrownBy(() ->
            enrichment.suggestRules(
                sam,
                created.key(),
                new OntologyEnrichmentService.RuleSuggestionRequest(
                    "SELECT * FROM unknown_secret_table", "bad")))
        .isInstanceOf(BiException.class);
  }

  @Test
  void refusesRulesThatCannotBecomeCalculatedFields() {
    Scope sam = DemoModel.steward("sam");
    dataSources.sync("*", "warehouse");
    var created =
        modeling.create(
            sam.tenant(),
            sam.userId(),
            new ModelingService.CreateRequest(
                "ds_rule_refuse_demo", "规则拒绝演示", null, "trade", "warehouse", "fct_traffic_di"));

    // 不支持的写法、草稿里没有的列、类型不符，都说明是哪条规则、为什么。
    assertThatThrownBy(
            () -> adopt(sam, created, "CASE WHEN f.channel LIKE '直%' THEN 'a' END AS live", "live"))
        .isInstanceOf(BiException.class)
        .hasMessageContaining("live")
        .hasMessageContaining("LIKE");
    assertThatThrownBy(() -> adopt(sam, created, "CASE WHEN f.nope = 1 THEN 'a' END AS t", "t"))
        .hasMessageContaining("nope");
    assertThatThrownBy(() -> adopt(sam, created, "CASE WHEN f.channel = 1 THEN 'a' END AS t", "t"))
        .hasMessageContaining("类型不同");
    // 不覆盖草稿里已有的字段。
    assertThatThrownBy(() ->
            adopt(sam, created, "CASE WHEN f.channel = '直播' THEN 'a' END AS channel", "channel"))
        .hasMessageContaining("同名");
    // 有一条不能采纳时都不采纳，也不留下溯源记录。
    String two =
        "CASE WHEN f.channel = '直播' THEN 'a' END AS good,"
            + " CASE WHEN f.channel LIKE 'x' THEN 'a' END AS bad";
    assertThatThrownBy(() -> adopt(sam, created, two, "good", "bad")).hasMessageContaining("bad");
    assertThat(provenanceStore.listByPrefix(sam.tenant(), "DATASET_FIELD", created.key() + ":"))
        .isEmpty();
  }

  @Test
  void adoptingAChangedRuleAgainKeepsTheFieldSettings() {
    Scope sam = DemoModel.steward("sam");
    dataSources.sync("*", "warehouse");
    var created =
        modeling.create(
            sam.tenant(),
            sam.userId(),
            new ModelingService.CreateRequest(
                "ds_rule_again_demo", "规则更新演示", null, "trade", "warehouse", "fct_traffic_di"));
    var first =
        adopt(sam, created, "CASE WHEN f.channel = '直播' THEN 'a' ELSE 'b' END AS grp", "grp");
    var again =
        enrichment.adoptRules(
            sam,
            created.key(),
            new OntologyEnrichmentService.AdoptRulesRequest(
                first.draft(),
                "SELECT CASE WHEN f.channel = '搜索' THEN 'a' ELSE 'b' END AS grp,"
                    + " CASE WHEN f.page_view > 100 THEN 1 ELSE 0 END AS busy,"
                    + " CASE WHEN f.visitor_phone IS NULL THEN '无' ELSE '有' END AS has_phone"
                    + " FROM fct_traffic_di f",
                null,
                List.of("grp", "busy", "has_phone")));
    var grp = again.draft().field("grp").orElseThrow();
    assertThat(grp.calc().expression()).contains("搜索");
    assertThat(grp.dimension()).isEqualTo(first.draft().field("grp").orElseThrow().dimension());
    assertThat(again.draft().dimensions()).filteredOn(d -> d.key().startsWith("grp")).hasSize(1);
    // 数字结果作为度量，不需要维度；引用敏感列的字段沿用其密级。
    var busy = again.draft().field("busy").orElseThrow();
    assertThat(busy.role()).isEqualTo(SemanticType.MEASURE);
    assertThat(busy.dimension()).isNull();
    assertThat(again.draft().field("has_phone").orElseThrow().sensitivity())
        .isEqualTo(again.draft().field("visitor_phone").orElseThrow().sensitivity())
        .isGreaterThanOrEqualTo(2);
  }

  private OntologyEnrichmentService.AdoptRulesResponse adopt(
      Scope scope, DatasetRecord dataset, String select, String... aliases) {
    return enrichment.adoptRules(
        scope,
        dataset.key(),
        new OntologyEnrichmentService.AdoptRulesRequest(
            dataset.draft(),
            "SELECT " + select + " FROM fct_traffic_di f",
            "prod",
            List.of(aliases)));
  }

  @Test
  void refreshesAndListsSanitizedValueProfilesWithTenantIsolation() {
    Scope sam = DemoModel.steward("sam");
    dataSources.sync("*", "warehouse");
    var created =
        modeling.create(
            sam.tenant(),
            sam.userId(),
            new ModelingService.CreateRequest(
                "ds_value_profile_demo", "值域画像演示", null, "trade", "warehouse", "fct_traffic_di"));

    List<FieldValueProfile> profiles = enrichment.refreshValueProfiles(sam, created.key());
    assertThat(profiles).isNotEmpty();
    assertThat(profiles)
        .anySatisfy(p -> {
          assertThat(p.columnName()).isEqualTo("channel");
          assertThat(p.protectedColumn()).isFalse();
          assertThat(p.sampledRows()).isPositive();
          assertThat(p.topValues()).isNotEmpty();
        });
    // Sensitive column visitor_phone must never have any values sampled.
    assertThat(profiles)
        .anySatisfy(p -> {
          assertThat(p.columnName()).isEqualTo("visitor_phone");
          assertThat(p.protectedColumn()).isTrue();
          assertThat(p.minValue()).isNull();
          assertThat(p.maxValue()).isNull();
          assertThat(p.topValues()).isEmpty();
        });

    List<FieldValueProfile> loaded = enrichment.listValueProfiles(sam, created.key());
    assertThat(loaded).hasSize(profiles.size());

    // Provenance store round-trip with tenant isolation.
    RuleProvenance prov =
        new RuleProvenance(
            "REFERENCE_SQL",
            "prod_traffic_v1",
            "0123456789abcdef",
            "fedcba9876543210",
            Instant.parse("2026-12-24T10:00:00Z"));
    provenanceStore.save(sam.tenant(), "METRIC_CALIBER", "gmv@v1", prov);
    assertThat(provenanceStore.find(sam.tenant(), "METRIC_CALIBER", "gmv@v1")).contains(prov);
    assertThat(provenanceStore.find("other_tenant", "METRIC_CALIBER", "gmv@v1")).isEmpty();
  }

  @Test
  void recordsAndAggregatesSanitizedQueryDifferencesPerTenant() {
    Scope sam = DemoModel.steward("sam");
    Scope otherTenant =
        new Scope("t_other", sam.workspace(), "steward2", sam.roles(), sam.attributes(), 2);

    SemanticQuery original =
        new SemanticQuery(
            "semq/v1",
            "ds_trade",
            List.of(SemanticQuery.MetricRef.of("gmv")),
            List.of(),
            List.of(SemanticQuery.DimensionRef.of("channel")),
            null,
            null,
            new TimeSpec(
                null, null, TimeSpec.TimeRange.relative("last_week", null), List.of(), null, null),
            List.of(),
            100,
            null);
    SemanticQuery edited =
        new SemanticQuery(
            "semq/v1",
            "ds_trade",
            List.of(SemanticQuery.MetricRef.of("gmv")),
            List.of(),
            List.of(SemanticQuery.DimensionRef.of("channel")),
            FilterNode.leaf("is_test", "eq", "SENSITIVE_LITERAL"),
            null,
            new TimeSpec(
                null, null, TimeSpec.TimeRange.relative("last_week", null), List.of(), null, null),
            List.of(),
            100,
            null);

    var summary =
        enrichment.recordQueryDifference(
            sam,
            new OntologyEnrichmentService.QueryDifferenceRequest(
                "sess-1", "ds_trade", original, edited));
    assertThat(summary.empty()).isFalse();
    assertThat(summary.changes())
        .extracting(SemanticQueryDifference.ChangeEntry::kind)
        .containsExactly(SemanticQueryDifference.ChangeKind.FILTER_ADDED);
    assertThat(summary.changes().toString()).doesNotContain("SENSITIVE_LITERAL");

    // Record a second occurrence to verify pattern aggregation.
    enrichment.recordQueryDifference(
        sam,
        new OntologyEnrichmentService.QueryDifferenceRequest(
            "sess-2", "ds_trade", original, edited));

    var patterns = enrichment.listDifferencePatterns(sam, 90, 20);
    assertThat(patterns)
        .anySatisfy(p -> {
          assertThat(p.signature()).isEqualTo(summary.signature());
          assertThat(p.occurrences()).isGreaterThanOrEqualTo(2);
        });
    assertThat(enrichment.listDifferencePatterns(otherTenant, 90, 20)).isEmpty();
  }
}

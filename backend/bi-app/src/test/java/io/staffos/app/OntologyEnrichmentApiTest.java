package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.app.intelligence.OntologyEnrichmentService;
import io.staffos.app.store.RuleProvenanceStore;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.FieldValueProfile;
import io.staffos.modeling.ModelingService;
import io.staffos.query.demo.DemoModel;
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
          SUM(f.page_views) AS total_pv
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
}

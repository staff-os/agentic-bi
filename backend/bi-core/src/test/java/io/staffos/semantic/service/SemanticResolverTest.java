package io.staffos.semantic.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.semantic.DemoModel;
import io.staffos.semantic.model.BusinessTerm;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UsageRule;
import io.staffos.semantic.service.SemanticResolver.Meaning;
import io.staffos.semantic.service.SemanticResolver.Resolution;
import io.staffos.semantic.service.SemanticResolver.Status;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SemanticResolverTest {
  private static final SemanticModel MODEL = DemoModel.load();
  private static final Scope ALICE = new Scope("t1", "w1", "alice", Set.of("analyst"), Map.of(), 1);
  private static final Scope GUEST = new Scope("t1", "w1", "guest", Set.of("viewer"), Map.of(), 0);

  private static Resolution resolve(SemanticModel model, String term, Scope scope) {
    return new SemanticResolver().resolve(model, List.of(term), scope).getFirst();
  }

  private static UsageRule rule(
      String id, String tenant, UsageRule.Level level, String... metrics) {
    return new UsageRule(
        id,
        tenant,
        "说明" + id,
        List.of(metrics),
        List.of(),
        LocalDate.of(2026, 3, 1),
        null,
        level,
        "sam");
  }

  @Test
  void aSynonymResolvesToItsMetricWithTheCaliberAndDimensions() {
    Resolution r = resolve(MODEL, "成交额", ALICE);
    assertThat(r.status()).isEqualTo(Status.RESOLVED);
    Meaning m = r.meanings().getFirst();
    assertThat(m.key()).isEqualTo("gmv");
    assertThat(m.matchedOn()).isEqualTo("synonym");
    assertThat(m.caliber()).contains("求和");
    assertThat(m.dimensions()).extracting(d -> d.key()).contains("area", "channel");
    assertThat(m.dimensions()).extracting(d -> d.key()).doesNotContain("category");
  }

  @Test
  void valuesAndDimensionsResolveToo() {
    Meaning live = resolve(MODEL, "直播", ALICE).meanings().getFirst();
    assertThat(live.key()).isEqualTo("channel");
    assertThat(live.value()).isEqualTo("直播");
    assertThat(live.dimensions()).isEmpty();
    assertThat(resolve(MODEL, "渠道", ALICE).status()).isEqualTo(Status.RESOLVED);
  }

  @Test
  void partOfANameIsLeftForTheAskerToSettle() {
    Resolution r = resolve(MODEL, "金额", ALICE);
    assertThat(r.status()).isEqualTo(Status.AMBIGUOUS);
    assertThat(r.meanings()).extracting(Meaning::key).contains("gmv", "refund_amount");
    assertThat(r.meanings()).noneMatch(Meaning::exact);
    assertThat(r.total()).isEqualTo(r.meanings().size());
  }

  @Test
  void aWordForTwoThingsIsAmbiguous() {
    SemanticModel both =
        MODEL.toBuilder()
            .putTerm(term("a", "t1", "gmv", "收入"))
            .putTerm(term("b", "t1", "order_cnt", "收入"))
            .build();
    Resolution r = resolve(both.forTenant("t1"), "收入", ALICE);
    assertThat(r.status()).isEqualTo(Status.AMBIGUOUS);
    assertThat(r.meanings()).extracting(Meaning::key).containsExactlyInAnyOrder("gmv", "order_cnt");
  }

  private static BusinessTerm term(String id, String tenant, String metric, String text) {
    return new BusinessTerm(id, tenant, BusinessTerm.Kind.METRIC, metric, null, text);
  }

  @Test
  void otherTenantsWordsAndHiddenMetricsAreNotFound() {
    SemanticModel theirs = MODEL.toBuilder().putTerm(term("a", "t2", "gmv", "流水额")).build();
    assertThat(resolve(theirs.forTenant("t1"), "流水额", ALICE).status()).isEqualTo(Status.NOT_FOUND);
    assertThat(resolve(theirs.forTenant("t2"), "流水额", ALICE).status()).isEqualTo(Status.RESOLVED);
    // 库存属于供应链，金额字段高于访客的密级。
    assertThat(resolve(MODEL, "期末库存", ALICE).status()).isEqualTo(Status.NOT_FOUND);
    assertThat(resolve(MODEL, "GMV", GUEST).status()).isEqualTo(Status.NOT_FOUND);
  }

  @Test
  void notesOfTheTenantComeAlongTheStrongestFirst() {
    SemanticModel noted =
        MODEL.toBuilder()
            .putRule(rule("1", "t1", UsageRule.Level.NOTE, "gmv"))
            .putRule(rule("2", "t1", UsageRule.Level.BLOCK, "gmv"))
            .putRule(rule("3", "t2", UsageRule.Level.WARN, "gmv"))
            .putRule(rule("4", "t1", UsageRule.Level.WARN, "order_cnt"))
            .putRule(rule("5", "t1", UsageRule.Level.WARN, "gmv", "stock_qty"))
            .build();
    Meaning m = resolve(noted, "GMV", ALICE).meanings().getFirst();
    assertThat(m.notes()).extracting(n -> n.text()).containsExactly("说明2", "说明1");
    assertThat(m.notes().getFirst().from()).isEqualTo(LocalDate.of(2026, 3, 1));
  }
}

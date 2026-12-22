package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.result.QueryResult;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.result.UsageNote;
import io.staffos.semantic.model.UsageRule;
import io.staffos.semantic.model.UsageRule.Level;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class UsageRulesTest {
  private static final QueryFixture F = QueryFixture.shared();
  private static final String GMV = "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}";
  private static final String BY_AREA =
      "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}}}";

  private final InMemorySemanticRepository semantics =
      new InMemorySemanticRepository(F.semantics.current());
  private final QueryService service =
      new QueryService(
          semantics,
          F.compiler,
          new JdbcQueryExecutor(Map.of("warehouse", F.dataSource)),
          new ResultCache(Clock.systemUTC(), Duration.ofMinutes(10), 10),
          new ResultStore(10),
          QueryLimits.DEFAULTS,
          ObservationRegistry.NOOP);
  private final Scope alice = DemoModel.analyst("ur", "华东");
  private int rules;

  private String rule(
      Level level,
      String text,
      List<String> metrics,
      List<String> dimensions,
      @Nullable LocalDate from,
      @Nullable LocalDate to) {
    String id = "r" + ++rules;
    semantics.update(b ->
        b.putRule(
            new UsageRule(id, alice.tenant(), text, metrics, dimensions, from, to, level, "sam")));
    return id;
  }

  private QueryResult run(String q) {
    return service.execute(Q.of(q), alice);
  }

  private List<String> notes(String q) {
    return run(q).notes().stream().map(UsageNote::text).toList();
  }

  @Test
  void notesFollowTheMetricsSplitsAndFiltersOfTheQuery() {
    rule(Level.NOTE, "按支付日统计", List.of("gmv"), List.of(), null, null);
    rule(Level.WARN, "大区在 10 月调整过", List.of(), List.of("area"), null, null);
    rule(Level.NOTE, "与 GMV 无关", List.of("uv"), List.of(), null, null);
    assertThat(notes(GMV)).containsExactly("按支付日统计");
    assertThat(notes(BY_AREA)).containsExactly("大区在 10 月调整过", "按支付日统计");
    assertThat(
            notes(
                "{'metrics':['gmv'],'filters':{'field':'area','op':'eq','value':'华东'},"
                    + "'time':{'range':{'relative':'last_week'}}}"))
        .contains("大区在 10 月调整过");
  }

  @Test
  void figuresNeverChangeAndCachedResultsSayWhatHoldsNow() {
    QueryResult plain = run(GMV);
    assertThat(plain.notes()).isEmpty();
    String id = rule(Level.WARN, "注意", List.of("gmv"), List.of(), null, null);
    QueryResult noted = run(GMV);
    assertThat(noted.rows()).isEqualTo(plain.rows());
    assertThat(noted.notes()).hasSize(1);
    semantics.update(b -> b.removeRule(id));
    assertThat(run(GMV).notes()).isEmpty();
  }

  @Test
  void theDaysReadDecideIncludingTheComparisonPeriod() {
    LocalDate start = run(GMV).lineage().resolvedTime().start();
    rule(Level.WARN, "上上周数据不全", List.of("gmv"), List.of(), start.minusDays(7), start.minusDays(1));
    rule(Level.NOTE, "很久以前", List.of("gmv"), List.of(), null, start.minusDays(60));
    assertThat(notes(GMV)).isEmpty();
    assertThat(
            notes(
                "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'compare':['wow']}}"))
        .containsExactly("上上周数据不全");
  }

  @Test
  void aBlockGivesTheReasonInsteadOfTheFigure() {
    String open = run(BY_AREA).resultId();
    rule(Level.BLOCK, "GMV 不支持按大区查看", List.of("gmv"), List.of("area"), null, null);
    for (org.assertj.core.api.ThrowableAssert.ThrowingCallable call :
        List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
            () -> run(BY_AREA),
            () -> service.page(Q.of(BY_AREA), alice),
            () -> service.analysisPage(Q.of(BY_AREA), alice),
            () -> service.result(open, alice))) {
      assertThatThrownBy(call)
          .isInstanceOfSatisfying(
              BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.USAGE_BLOCKED))
          .hasMessage("GMV 不支持按大区查看");
    }
    assertThat(run(GMV).rows()).isNotEmpty();
  }

  @Test
  void aRuleOnAComponentCoversTheMetricsMadeOfIt() {
    semantics.update(b -> CompositeMetricTest.withAov(semantics.current()).toBuilder());
    rule(Level.NOTE, "分子有调整", List.of("gmv"), List.of(), null, null);
    assertThat(notes("{'metrics':['aov'],'time':{'range':{'relative':'last_week'}}}"))
        .containsExactly("分子有调整");
  }

  @Test
  void otherTenantsSeeNothingAndAtMostThreeAreShown() {
    for (int i = 0; i < 5; i++) {
      rule(Level.NOTE, "说明 " + i, List.of("gmv"), List.of(), null, null);
    }
    assertThat(notes(GMV)).hasSize(UsageRules.MAX);
    Scope other = new Scope("t2", "w1", "zoe", alice.roles(), alice.attributes(), 1);
    assertThat(service.execute(Q.of(GMV), other).notes()).isEmpty();
  }
}

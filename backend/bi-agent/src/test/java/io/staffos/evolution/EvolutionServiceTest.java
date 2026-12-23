package io.staffos.evolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.service.CaliberGovernance;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EvolutionServiceTest {
  private static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
  private final Scope steward = DemoModel.steward("sam");
  private final Scope analyst = DemoModel.analyst("alice", "华东", "华南", "华北");
  private InMemorySemanticRepository semantics;
  private QueryService queries;
  private EvolutionService evolution;

  @BeforeEach
  void setUp() {
    Clock clock =
        Clock.fixed(
            ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZoneId.of("Asia/Shanghai"));
    semantics = new InMemorySemanticRepository(DemoModel.load(ANCHOR));
    JdbcDataSource ds = new JdbcDataSource();
    ds.setURL(
        "jdbc:h2:mem:evo"
            + System.nanoTime()
            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    DemoWarehouse.load(ds, ANCHOR);
    queries =
        new QueryService(
            semantics,
            new SemanticCompiler(
                new PermissionEngine(), new TimeResolver(clock, ZoneId.of("Asia/Shanghai"), 1)),
            new JdbcQueryExecutor(Map.of("warehouse", ds)),
            new ResultCache(clock, Duration.ofMinutes(1), 10),
            new ResultStore(10),
            QueryLimits.DEFAULTS,
            ObservationRegistry.NOOP);
    evolution =
        new EvolutionService(
            semantics, new CaliberGovernance(semantics, List.of()), queries, clock);
  }

  private double gmvLastWeek() {
    var q =
        new QueryParser()
            .parse(
                "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"time\":{\"range\":\"last_week\"},\"options\":{\"cache\":\"bypass\"}}");
    return ((Number) queries.execute(q, steward).rows().get(0).get("gmv")).doubleValue();
  }

  @Test
  void caliberChangesAreReplayedBeforeTheyGoLive() {
    List<SettlementCard> cards = evolution.observe("以后GMV都不含线下渠道", analyst);
    assertThat(cards)
        .singleElement()
        .satisfies(c -> {
          assertThat(c.type()).isEqualTo(CardType.METRIC_CALIBER);
          assertThat(c.proposal())
              .containsEntry("metric", "gmv")
              .containsEntry("dimension", "channel")
              .containsEntry("value", "线下");
          assertThat(c.status()).isEqualTo(CardStatus.PENDING);
        });
    String id = cards.get(0).id();
    double before = gmvLastWeek();

    assertThatThrownBy(() -> evolution.confirm(id, analyst))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));

    SettlementCard verifying = evolution.confirm(id, steward);
    assertThat(verifying.status()).isEqualTo(CardStatus.VERIFYING);
    assertThat(verifying.caliber()).isEqualTo("gmv@v3");
    assertThat(verifying.replay().rows())
        .singleElement()
        .satisfies(r -> {
          assertThat(r.verifiedQuery()).isEqualTo("vq_channel_gmv_last_week");
          assertThat(r.after()).isLessThan(r.before());
          assertThat(r.change()).isBetween(-0.15, -0.05);
        });
    // Nothing changed for users yet.
    assertThat(semantics.current().metric("gmv").orElseThrow().defaultCaliber())
        .isEqualTo("gmv@v2");
    assertThat(gmvLastWeek()).isEqualTo(before);

    evolution.activate(id, steward);
    assertThat(semantics.current().metric("gmv").orElseThrow().defaultCaliber())
        .isEqualTo("gmv@v3");
    assertThat(semantics.current().verifiedQuery("vq_channel_gmv_last_week").orElseThrow().status())
        .isEqualTo(VerifiedQueryStatus.NEEDS_REVIEW);
    assertThat(gmvLastWeek()).isLessThan(before);

    assertThat(evolution.rollback(id, steward).status()).isEqualTo(CardStatus.ROLLED_BACK);
    assertThat(semantics.current().metric("gmv").orElseThrow().defaultCaliber())
        .isEqualTo("gmv@v2");
    assertThat(gmvLastWeek()).isEqualTo(before);
  }

  @Test
  void cardsAndReplayedQuestionsStayInTheTenant() {
    var shared = semantics.current().verifiedQuery("vq_channel_gmv_last_week").orElseThrow();
    semantics.update(b -> {
      for (String tenant : List.of("t1", "t2")) {
        b.putVerifiedQuery(
            new io.staffos.semantic.model.VerifiedQuery(
                "vq_" + tenant,
                tenant + "的问句",
                tenant,
                shared.query(),
                shared.metrics(),
                shared.dimensions(),
                "sam",
                0,
                shared.lastVerified(),
                VerifiedQueryStatus.ACTIVE,
                tenant));
      }
      return b;
    });
    Scope other = new Scope("t2", "w1", "sam", steward.roles(), steward.attributes(), 2);
    String id = evolution.observe("以后GMV都不含线下渠道", analyst).get(0).id();
    assertThat(evolution.cards(steward)).hasSize(1);
    assertThat(evolution.cards(other)).isEmpty();
    assertThatThrownBy(() -> evolution.confirm(id, other))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
    assertThat(evolution.confirm(id, steward).replay().rows())
        .extracting(ReplayReport.Row::verifiedQuery)
        .containsExactlyInAnyOrder("vq_channel_gmv_last_week", "vq_t1");
  }

  @Test
  void aliasesGoLiveOnConfirmation() {
    List<SettlementCard> cards = evolution.observe("华东一区就是华东", analyst);
    assertThat(cards)
        .singleElement()
        .satisfies(c -> assertThat(c.type()).isEqualTo(CardType.DIMENSION_VALUE_ALIAS));
    evolution.confirm(cards.get(0).id(), steward);
    assertThat(
            semantics
                .current()
                .dimension("area")
                .orElseThrow()
                .findValue("华东一区")
                .orElseThrow()
                .value())
        .isEqualTo("华东");
    assertThat(evolution.observe("华东一区就是华东", analyst)).isEmpty();
  }

  @Test
  void rejectedCaliberDraftsAreRetired() {
    String id = evolution.observe("GMV 不算直播", analyst).get(0).id();
    SettlementCard verifying = evolution.confirm(id, steward);
    assertThat(evolution.reject(id, steward).status()).isEqualTo(CardStatus.REJECTED);
    assertThat(semantics.current().caliber(verifying.caliber()).orElseThrow().status().name())
        .isEqualTo("RETIRED");
    assertThatThrownBy(() -> evolution.activate(id, steward)).hasMessageContaining("REJECTED");
  }

  @Test
  void ordinaryMessagesCreateNoCards() {
    assertThat(evolution.observe("上周各渠道GMV是多少", analyst)).isEmpty();
  }
}

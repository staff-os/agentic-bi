package io.staffos.evolution;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.agent.event.InMemorySessionEventStore;
import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.InMemoryQuestionMemory;
import io.staffos.common.Scope;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.BusinessTerm.Kind;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProposalMinerTest {
  private static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
  private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  private final Scope steward = DemoModel.steward("sam");
  private final Clock clock =
      Clock.fixed(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
  private final InMemorySemanticRepository semantics =
      new InMemorySemanticRepository(DemoModel.load(ANCHOR));
  private final InMemoryQuestionMemory memory = new InMemoryQuestionMemory();
  private final List<WordChoices.Choice> made = new ArrayList<>();
  private int sessions;
  private EvolutionService evolution;
  private ProposalMiner miner;

  @BeforeEach
  void setUp() {
    QueryService queries =
        new QueryService(
            semantics,
            new SemanticCompiler(new PermissionEngine(), new TimeResolver(clock, ZONE, 1)),
            new JdbcQueryExecutor(Map.of()),
            new ResultCache(clock, Duration.ofMinutes(1), 10),
            new ResultStore(10),
            QueryLimits.DEFAULTS,
            ObservationRegistry.NOOP);
    SemanticCheck check =
        new SemanticCheck(
            queries, memory, new InMemorySessionEventStore(clock), (t, s, l) -> List.of(), clock);
    CaliberProposals none =
        new CaliberProposals() {
          @Override
          public boolean includes(Condition condition) {
            return false;
          }

          @Override
          public String draft(Scope s, Condition condition, String reason) {
            throw new UnsupportedOperationException();
          }

          @Override
          public void discard(Scope s, String caliber) {
            throw new UnsupportedOperationException();
          }

          @Override
          public Progress progress(String caliber) {
            return Progress.OPEN;
          }
        };
    evolution = new EvolutionService(semantics, new InMemoryProposalStore(), check, none, clock);
    WordChoices choices =
        new WordChoices() {
          @Override
          public List<String> tenants(Instant since) {
            return made.isEmpty() ? List.of() : List.of(steward.tenant());
          }

          @Override
          public List<Choice> choices(String tenant, Instant since, int limit) {
            return tenant.equals(steward.tenant()) ? List.copyOf(made) : List.of();
          }
        };
    miner = new ProposalMiner(semantics, choices, evolution, queries, clock);
  }

  private void picked(String user, String word, Kind kind, String name) {
    made.add(
        new WordChoices.Choice(
            "s" + ++sessions, user, word, kind, name, clock.instant().minusSeconds(60)));
  }

  private String metricName(String key) {
    return semantics.current().metric(key).orElseThrow().name();
  }

  private void rated(int n, String user, String comment, Duration ago) {
    Instant at = clock.instant().minus(ago);
    memory.save(
        new AnswerFeedback(
            "f" + n,
            1,
            steward.tenant(),
            user,
            "q",
            "q",
            "",
            "down",
            "metric",
            comment,
            1L,
            at,
            at));
  }

  @Test
  void theSameChoiceThreeTimesMakesOneCard() {
    String gmv = metricName("gmv");
    picked("alice", "流水额", Kind.METRIC, gmv);
    picked("bob", "流水额", Kind.METRIC, gmv);
    miner.run();
    assertThat(evolution.cards(steward)).isEmpty();
    picked("alice", "流水额", Kind.METRIC, gmv);
    miner.run();
    miner.run();
    SettlementCard card = evolution.cards(steward).getFirst();
    assertThat(evolution.cards(steward)).hasSize(1);
    assertThat(card.type()).isEqualTo(CardType.METRIC_SYNONYM);
    assertThat(card.title()).isEqualTo("指标「" + gmv + "」新增同义词「流水额」");
    assertThat(card.people()).isEqualTo(2);
    assertThat(card.times()).isEqualTo(3);
    assertThat(card.evidence()).contains("流水额").contains(gmv);

    evolution.check(card.id(), steward);
    evolution.confirm(card.id(), "业务方确认", steward);
    assertThat(semantics.current("t1").metric("gmv").orElseThrow().synonyms()).contains("流水额");
    assertThat(semantics.current().metric("gmv").orElseThrow().synonyms()).doesNotContain("流水额");
    miner.run();
    assertThat(evolution.cards(steward)).hasSize(1);
    evolution.revoke(card.id(), null, steward);
    miner.run();
    assertThat(evolution.cards(steward)).hasSize(1);
  }

  @Test
  void onePersonOrDividedOpinionsAreNotEnough() {
    for (int i = 0; i < 5; i++) {
      picked("alice", "流水额", Kind.METRIC, metricName("gmv"));
    }
    for (String user : List.of("alice", "bob", "carol")) {
      picked(user, "成单", Kind.METRIC, metricName("order_cnt"));
      picked(user, "成单", Kind.METRIC, metricName("gmv"));
    }
    miner.run();
    assertThat(evolution.cards(steward)).isEmpty();
  }

  @Test
  void reservedWordsAndUnknownChoicesAreIgnored() {
    for (String user : List.of("alice", "bob", "carol")) {
      picked(user, "同比", Kind.METRIC, metricName("gmv"));
      picked(user, "流水额", Kind.METRIC, "已下线的指标");
    }
    miner.run();
    assertThat(evolution.cards(steward)).isEmpty();
  }

  @Test
  void aDimensionWordBecomesADimensionSynonym() {
    String name = semantics.current().dimension("channel").orElseThrow().name();
    for (String user : List.of("alice", "bob", "carol")) {
      picked(user, "来路", Kind.DIMENSION, name);
    }
    miner.run();
    SettlementCard card = evolution.cards(steward).getFirst();
    assertThat(card.type()).isEqualTo(CardType.DIMENSION_SYNONYM);
    evolution.check(card.id(), steward);
    evolution.confirm(card.id(), "确认", steward);
    assertThat(semantics.current("t1").dimension("channel").orElseThrow().synonyms())
        .contains("来路");
  }

  @Test
  void aStewardsCorrectionIsEnoughOnItsOwn() {
    semantics.update(b ->
        b.putVerifiedQuery(
            new VerifiedQuery(
                "vq1",
                "上周流水额是多少",
                "h1",
                "{\"version\":\"sq/1\",\"metrics\":[\"gmv\"],"
                    + "\"time\":{\"range\":{\"relative\":\"last_week\"}}}",
                List.of("gmv"),
                List.of(),
                "sam",
                0,
                clock.instant(),
                VerifiedQueryStatus.ACTIVE,
                steward.tenant())));
    miner.run();
    miner.run();
    assertThat(evolution.cards(steward))
        .singleElement()
        .satisfies(c -> {
          assertThat(c.proposal()).containsEntry("alias", "流水额").containsEntry("metric", "gmv");
          assertThat(c.proposal().get("source")).asString().contains("上周流水额是多少");
          assertThat(c.evidence()).isNull();
        });
  }

  @Test
  void complaintsThatWaitTooLongOrRepeatAreCalledOut() {
    FeedbackSignals signals = new FeedbackSignals(evolution, memory, semantics, clock);
    assertThat(signals.read(steward).remind()).isFalse();
    rated(1, "alice", "3 月线下数据不全", Duration.ofDays(1));
    rated(2, "bob", "3月线下数据不全。", Duration.ofDays(1));
    rated(3, "bob", "别的", Duration.ofDays(1));
    assertThat(signals.read(steward).waiting()).isEqualTo(3);
    assertThat(signals.read(steward).remind()).isFalse();
    assertThat(signals.read(steward).repeated()).isEmpty();
    rated(4, "alice", "3月线下数据不全", Duration.ofDays(8));
    FeedbackSignals.Signals now = signals.read(steward);
    assertThat(now.remind()).isTrue();
    assertThat(now.repeated())
        .singleElement()
        .satisfies(r -> {
          assertThat(r.people()).isEqualTo(2);
          assertThat(r.times()).isEqualTo(3);
        });
  }
}

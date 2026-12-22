package io.staffos.evolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.InMemorySessionEventStore;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.InMemoryQuestionMemory;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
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
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
  private SemanticCheck check;
  private InMemorySessionEventStore events;
  private Clock clock;
  private final InMemoryProposalStore store = new InMemoryProposalStore();
  private final InMemoryQuestionMemory memory = new InMemoryQuestionMemory();
  private final Calibers calibers = new Calibers();
  private List<String> asked = List.of();

  /** Metric management, as far as cards see it. */
  private static final class Calibers implements CaliberProposals {
    Progress progress = Progress.OPEN;
    boolean included;
    final List<Condition> drafts = new ArrayList<>();
    final List<String> discarded = new ArrayList<>();

    @Override
    public boolean includes(Condition condition) {
      return included;
    }

    @Override
    public String draft(Scope steward, Condition condition, String reason) {
      drafts.add(condition);
      return condition.metric() + "@v3";
    }

    @Override
    public void discard(Scope steward, String caliber) {
      discarded.add(caliber);
    }

    @Override
    public Progress progress(String caliber) {
      return progress;
    }
  }

  @BeforeEach
  void setUp() {
    clock =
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
    events = new InMemorySessionEventStore(clock);
    check = new SemanticCheck(queries, memory, events, (tenant, since, limit) -> asked, clock);
    evolution = new EvolutionService(semantics, store, check, calibers, clock);
  }

  private SettlementCard said(String message) {
    return evolution.observe("s1", message, analyst).getFirst();
  }

  private static void conflict(ThrowingCallable call, String message) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT))
        .hasMessageContaining(message);
  }

  private boolean known(String alias) {
    return known(alias, analyst.tenant());
  }

  private boolean known(String alias, String tenant) {
    return semantics.current(tenant).dimensions().stream()
        .anyMatch(d -> d.findValue(alias).isPresent());
  }

  private Scope admin(String tenant) {
    return new Scope(tenant, "w1", "ada", Set.of(Scope.ADMIN), Map.of(), 3);
  }

  private SettlementCard live(String message) {
    SettlementCard c = said(message);
    evolution.check(c.id(), steward);
    return evolution.confirm(c.id(), "业务方确认", steward);
  }

  private String filter(String question, String tenant) {
    var o =
        new RuleBasedQuestionParser(queries::today)
            .parse(question, semantics.current(tenant), admin(tenant));
    return ((ParseOutcome.Understood) o).frame().filters().toString();
  }

  private static final String BY_CHANNEL =
      "{\"version\":\"sq/1\",\"metrics\":[\"gmv\"],\"dimensions\":[\"channel\"],"
          + "\"time\":{\"range\":{\"relative\":\"last_week\"}}}";

  private void verified(String tenant, String question) {
    semantics.update(b ->
        b.putVerifiedQuery(
            new VerifiedQuery(
                "vq_" + tenant,
                question,
                tenant + question,
                BY_CHANNEL,
                List.of("gmv"),
                List.of("channel"),
                "sam",
                0,
                clock.instant(),
                VerifiedQueryStatus.ACTIVE,
                tenant)));
  }

  @Test
  void anAliasNeedsACheckAndAReasonWhenLittleIsKnownAboutIt() {
    SettlementCard c = said("华东一区就是华东");
    assertThat(c.type()).isEqualTo(CardType.DIMENSION_VALUE_ALIAS);
    assertThatThrownBy(() -> evolution.check(c.id(), analyst))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    // Confirming unseen warnings shows them first.
    conflict(() -> evolution.confirm(c.id(), "确认过", steward), "请核对");
    CheckReport report = evolution.card(c.id(), steward).check();
    assertThat(report).isNotNull();
    assertThat(report.blockers()).isEmpty();
    assertThat(report.warnings()).anyMatch(w -> w.contains("没有已知问题包含「华东一区」"));
    conflict(() -> evolution.confirm(c.id(), " ", steward), "理由");
    assertThat(known("华东一区")).isFalse();

    SettlementCard live = evolution.confirm(c.id(), "业务方确认", steward);
    assertThat(live.status()).isEqualTo(CardStatus.ACTIVE);
    assertThat(live.reviewedBy()).isEqualTo("sam");
    assertThat(live.reviewNote()).isEqualTo("业务方确认");
    assertThat(known("华东一区")).isTrue();
    assertThat(evolution.observe("s2", "华东一区就是华东", analyst)).isEmpty();
    conflict(() -> evolution.reject(c.id(), null, steward), "已经处理过");
  }

  @Test
  void aNameInUseCannotBecomeAnAlias() {
    SettlementCard c = said("渠道就是直播");
    assertThat(evolution.check(c.id(), steward).check().blockers())
        .singleElement()
        .asString()
        .contains("已经用于");
    conflict(() -> evolution.confirm(c.id(), "确认", steward), "不能生效");
    assertThat(known("渠道")).isFalse();
    assertThat(evolution.card(c.id(), steward).status()).isEqualTo(CardStatus.PENDING);
  }

  @Test
  void breakingAQuestionReadRightTodayBlocks() {
    verified(analyst.tenant(), "上周各渠道GMV是多少");
    SettlementCard c = said("各渠就是直播");
    CheckReport report = evolution.check(c.id(), steward).check();
    assertThat(report.blockers()).anyMatch(b -> b.contains("会变错"));
    assertThat(report.broken()).anyMatch(b -> b.question().equals("上周各渠道GMV是多少"));
    conflict(() -> evolution.confirm(c.id(), "确认", steward), "不能生效");
    assertThat(known("各渠")).isFalse();
  }

  @Test
  void sortingAndTheCurrentPeriodDoNotHideThatAQuestionWasRight() {
    // The built-in question is stored with an order and a weekly grain its words do not mention.
    CheckReport report = evolution.check(said("各渠就是直播").id(), steward).check();
    assertThat(report.broken()).extracting(CheckReport.Case::question).containsExactly("上周各渠道的GMV");
    assertThat(report.changed()).isEmpty();
  }

  @Test
  void aWordIsReadOnlyByItsTenantAndCanBeTakenBack() {
    SettlementCard c = live("华东一区就是华东");
    assertThat(known("华东一区", "t2")).isFalse();
    assertThat(filter("昨天华东一区的GMV", analyst.tenant())).isEqualTo("{area=[华东]}");
    assertThat(evolution.words(steward))
        .containsExactly(new EvolutionService.Word(c.id(), "华东一区", "大区「华东」", false, true, false));
    assertThat(evolution.words(admin("t2"))).isEmpty();
    assertThatThrownBy(() -> evolution.revoke(c.id(), null, analyst))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));

    SettlementCard gone = evolution.revoke(c.id(), "叫法变了", steward);
    assertThat(gone.status()).isEqualTo(CardStatus.REVOKED);
    assertThat(gone.reviewNote()).isEqualTo("叫法变了");
    assertThat(known("华东一区")).isFalse();
    assertThat(evolution.words(steward)).isEmpty();
    conflict(() -> evolution.revoke(c.id(), null, steward), "没有在使用");
    assertThat(evolution.observe("s2", "华东一区就是华东", analyst)).hasSize(1);
  }

  @Test
  void twoTenantsMayMeanDifferentThingsByOneWord() {
    live("大本营就是华东");
    Scope other = admin("t2");
    SettlementCard theirs = evolution.observe("s5", "大本营就是华南", other).getFirst();
    evolution.check(theirs.id(), other);
    evolution.confirm(theirs.id(), "确认", other);
    assertThat(filter("昨天大本营的GMV", "t1")).isEqualTo("{area=[华东]}");
    assertThat(filter("昨天大本营的GMV", "t2")).isEqualTo("{area=[华南]}");
    conflict(() -> evolution.share(theirs.id(), other), "其他租户");
  }

  @Test
  void anotherTenantsQuestionStopsSharingOnly() {
    semantics.update(b -> {
      for (VerifiedQuery q : semantics.current().verifiedQueries()) {
        b.putVerifiedQuery(q.withStatus(VerifiedQueryStatus.DISABLED));
      }
      return b;
    });
    verified("t2", "上周各渠道GMV是多少");
    SettlementCard c = said("各渠就是直播");
    CheckReport report = evolution.check(c.id(), steward).check();
    assertThat(report.blockers()).isEmpty();
    evolution.confirm(c.id(), "确认", steward);
    assertThatThrownBy(() -> evolution.share(c.id(), steward))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    assertThatThrownBy(() -> evolution.share(c.id(), admin("t1")))
        .hasMessage("这个词会影响其他租户的问题，不能设为共用");
    assertThat(known("各渠", "t2")).isFalse();
  }

  @Test
  void aSharedWordReachesEveryTenantAndOnlyAnAdministratorTakesItBack() {
    SettlementCard c = live("华东一区就是华东");
    evolution.share(c.id(), admin("t1"));
    assertThat(known("华东一区", "t2")).isTrue();
    assertThat(evolution.words(admin("t2")))
        .singleElement()
        .satisfies(w -> assertThat(w.revocable()).isFalse());
    assertThatThrownBy(() -> evolution.revoke(c.id(), null, steward))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    evolution.revoke(c.id(), null, admin("t1"));
    assertThat(known("华东一区", "t2")).isFalse();
  }

  @Test
  void answersRatedUpCountAsRight() {
    var query = queries.parser().parse(BY_CHANNEL);
    SessionEvent answer =
        events.append("s9", EventType.ANSWER, Map.of("query", query, "standalone", "上周各渠道的GMV"));
    memory.save(
        new AnswerFeedback(
            "s9",
            answer.seq(),
            analyst.tenant(),
            "alice",
            "上周各渠道的GMV",
            "上周各渠道的GMV",
            "",
            "up",
            null,
            null,
            null,
            clock.instant(),
            clock.instant()));
    CheckReport report = evolution.check(said("各渠就是直播").id(), steward).check();
    assertThat(report.broken()).anyMatch(b -> b.question().equals("上周各渠道的GMV"));
  }

  @Test
  void recentQuestionsAreCountedNotShown() {
    asked = List.of("昨天华东一区的GMV", "昨天各渠道GMV");
    CheckReport report = evolution.check(said("华东一区就是华东").id(), steward).check();
    assertThat(report.covering()).isEqualTo(1);
    assertThat(report.toString()).doesNotContain("昨天");
  }

  @Test
  void aModelChangedMeanwhileStopsTheConfirmationAndReopensTheCard() {
    SettlementCard c = said("华东一区就是华东");
    evolution.check(c.id(), steward);
    SemanticRepository moving =
        new SemanticRepository() {
          @Override
          public SemanticModel current() {
            return semantics.current();
          }

          @Override
          public SemanticModel update(UnaryOperator<SemanticModel.Builder> change) {
            semantics.update(b -> b);
            return semantics.update(change);
          }
        };
    EvolutionService racing = new EvolutionService(moving, store, check, calibers, clock);
    conflict(() -> racing.confirm(c.id(), "确认", steward), "语义模型已更新");
    assertThat(evolution.card(c.id(), steward).status()).isEqualTo(CardStatus.PENDING);
    assertThat(known("华东一区")).isFalse();
  }

  @Test
  void caliberChangesBecomeDraftsAndFollowTheirReview() {
    SettlementCard c = said("以后GMV都不含线下渠道");
    assertThat(c.type()).isEqualTo(CardType.METRIC_CALIBER);
    conflict(() -> evolution.check(c.id(), steward), "指标评审");
    long version = semantics.current().version();
    SettlementCard handed = evolution.confirm(c.id(), null, steward);
    assertThat(handed.status()).isEqualTo(CardStatus.VERIFYING);
    assertThat(handed.caliber()).isEqualTo("gmv@v3");
    assertThat(calibers.drafts)
        .containsExactly(new CaliberProposals.Condition("gmv", "channel", "ne", "线下"));
    assertThat(semantics.current().version()).isEqualTo(version);
    conflict(() -> evolution.reject(c.id(), null, steward), "指标目录");
    calibers.progress = CaliberProposals.Progress.ADOPTED;
    assertThat(evolution.cards(steward))
        .singleElement()
        .satisfies(x -> assertThat(x.status()).isEqualTo(CardStatus.ACTIVE));
    calibers.included = true;
    assertThat(evolution.observe("s2", "以后GMV都不含线下渠道", analyst)).isEmpty();
  }

  @Test
  void aDeletedDraftClosesItsCard() {
    SettlementCard c = said("GMV 不算直播");
    evolution.confirm(c.id(), null, steward);
    calibers.progress = CaliberProposals.Progress.DROPPED;
    assertThat(evolution.card(c.id(), steward).status()).isEqualTo(CardStatus.REJECTED);
  }

  @Test
  void theSameStatementAddsToOneCardAndStaysRejected() {
    Scope bob = DemoModel.analyst("bob", "华东");
    SettlementCard c = said("华东一区就是华东");
    assertThat(evolution.observe("s1", "华东一区就是华东", analyst)).hasSize(1);
    assertThat(evolution.observe("s2", "华东一区就是华东", bob)).hasSize(1);
    assertThat(evolution.cards(steward))
        .singleElement()
        .satisfies(x -> {
          assertThat(x.id()).isEqualTo(c.id());
          assertThat(x.people()).isEqualTo(2);
          assertThat(x.times()).isEqualTo(2);
        });
    evolution.reject(c.id(), "叫法不统一", steward);
    assertThat(evolution.observe("s3", "华东一区就是华东", analyst)).isEmpty();
    Clock later = Clock.offset(clock, EvolutionService.REJECTION_HOLDS.plusDays(1));
    EvolutionService next = new EvolutionService(semantics, store, check, calibers, later);
    assertThat(next.observe("s4", "华东一区就是华东", analyst)).hasSize(1);
  }

  @Test
  void cardsStayInTheTenant() {
    SettlementCard c = said("华东一区就是华东");
    Scope other = new Scope("t2", "w1", "sam", steward.roles(), steward.attributes(), 2);
    assertThat(evolution.cards(other)).isEmpty();
    assertThatThrownBy(() -> evolution.confirm(c.id(), "x", other))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
  }

  @Test
  void ordinaryMessagesCreateNoCards() {
    assertThat(evolution.observe("s1", "上周各渠道GMV是多少", analyst)).isEmpty();
  }
}

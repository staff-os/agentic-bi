package io.staffos.evolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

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
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.service.CaliberGovernance;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EvolutionServiceTest {
    private static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
    private final Scope steward = DemoModel.steward("sam");
    private final Scope other = DemoModel.admin("ada");
    private final Scope analyst = DemoModel.analyst("alice", "华东", "华南", "华北");
    private InMemorySemanticRepository semantics;
    private static final Duration LIMIT = Duration.ofSeconds(30);
    private QueryService queries;

    /** 最多返回 30 行，用来检查取不完的情况。 */
    private QueryService shortResults;

    private EvolutionService evolution;
    private MemoryCards cards;
    private Reviews reviews;
    private Clock clock;

    @BeforeEach
    void setUp() {
        clock =
                Clock.fixed(
                        ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)),
                        ZoneId.of("Asia/Shanghai"));
        semantics = new InMemorySemanticRepository(DemoModel.load(ANCHOR));
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:evo"
                        + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(ds, ANCHOR);
        queries = service(ds, QueryLimits.DEFAULTS);
        shortResults = service(ds, new QueryLimits(20, 30, 20, LIMIT, LIMIT));
        cards = new MemoryCards();
        reviews = new Reviews(semantics);
        evolution = new EvolutionService(semantics, reviews, cards, queries, clock);
    }

    private QueryService service(JdbcDataSource ds, QueryLimits limits) {
        return new QueryService(
                semantics,
                new SemanticCompiler(
                        new PermissionEngine(),
                        new TimeResolver(clock, ZoneId.of("Asia/Shanghai"), 1)),
                new JdbcQueryExecutor(Map.of("warehouse", ds)),
                new ResultCache(clock, Duration.ofMinutes(1), 10),
                new ResultStore(10),
                limits,
                ObservationRegistry.NOOP);
    }

    /** Metric management's review: the submitter cannot approve. */
    private static final class Reviews implements CaliberReviews {
        private final InMemorySemanticRepository semantics;
        private final CaliberGovernance governance;
        private final Map<String, String> submitters = new HashMap<>();
        private final Map<String, State> states = new HashMap<>();

        Reviews(InMemorySemanticRepository semantics) {
            this.semantics = semantics;
            this.governance = new CaliberGovernance(semantics, List.of());
        }

        @Override
        public String submit(
                Scope steward, String metric, List<FieldFilter> filters, String reason) {
            String id = governance.draftFromDefault(metric, filters, reason).id();
            governance.submit(id);
            submitters.put(id, steward.userId());
            states.put(id, State.REVIEW);
            return id;
        }

        @Override
        public State state(String caliber) {
            return states.getOrDefault(caliber, State.GONE);
        }

        @Override
        public boolean computes(String caliber, MetricCaliber proposed) {
            return semantics
                    .current()
                    .caliber(caliber)
                    .orElseThrow()
                    .contentSignature()
                    .equals(proposed.contentSignature());
        }

        /** The submitter took the version back, changed its filters and submitted it again. */
        void resubmit(String caliber, List<FieldFilter> filters) {
            MetricCaliber c = semantics.current().caliber(caliber).orElseThrow();
            semantics.update(b ->
                    b.putCaliber(
                            c.nextDraft(c.version(), filters, "改过")
                                    .withStatus(CaliberStatus.REVIEW, null)));
        }

        @Override
        public void approve(Scope steward, String metric, String caliber) {
            if (steward.userId().equals(submitters.get(caliber))) {
                throw new BiException(ErrorCode.PERMISSION_DENIED, "不能评审自己提交的口径");
            }
            governance.approve(caliber, steward);
            states.put(caliber, State.APPROVED);
        }

        @Override
        public void rollback(Scope steward, String metric, String reason) {
            governance.rollback(metric, steward);
        }

        String current(String metric) {
            return semantics.current().metric(metric).orElseThrow().defaultCaliber();
        }
    }

    private static final class MemoryCards implements SettlementCardStore {
        private final Map<String, SettlementCard> cards = new LinkedHashMap<>();

        @Override
        public void insert(SettlementCard card, String sessionId) {
            cards.put(card.id(), card);
        }

        @Override
        public List<SettlementCard> list(String tenant) {
            return cards.values().stream().filter(c -> c.tenant().equals(tenant)).toList();
        }

        @Override
        public Optional<SettlementCard> find(String tenant, String id) {
            return Optional.ofNullable(cards.get(id)).filter(c -> c.tenant().equals(tenant));
        }

        @Override
        public boolean update(SettlementCard card, CardStatus expected) {
            if (cards.get(card.id()).status() != expected) {
                return false;
            }
            cards.put(card.id(), card);
            return true;
        }

        @Override
        public void forgetEvidence(String tenant, String sessionId) {
            throw new UnsupportedOperationException();
        }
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
        List<SettlementCard> cards = evolution.observe("s1", "以后GMV都不含线下渠道", analyst);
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
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));

        SettlementCard verifying = evolution.confirm(id, steward);
        assertThat(verifying.status()).isEqualTo(CardStatus.VERIFYING);
        assertThat(verifying.caliber()).isEqualTo("gmv@v3");
        assertThat(verifying.confirmedBy()).isEqualTo("sam");
        assertThat(verifying.replay().caliber()).isEqualTo("gmv@v3");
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

        // Whoever submitted the change cannot put it live.
        assertThatThrownBy(() -> evolution.activate(id, steward))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
        assertThat(gmvLastWeek()).isEqualTo(before);

        assertThat(evolution.activate(id, other).status()).isEqualTo(CardStatus.ACTIVE);
        assertThat(semantics.current().metric("gmv").orElseThrow().defaultCaliber())
                .isEqualTo("gmv@v3");
        assertThat(
                        semantics
                                .current()
                                .verifiedQuery("vq_channel_gmv_last_week")
                                .orElseThrow()
                                .status())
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
        Scope outsider = new Scope("t2", "w1", "sam", steward.roles(), steward.attributes(), 2);
        String id = evolution.observe("s1", "以后GMV都不含线下渠道", analyst).get(0).id();
        assertThat(evolution.cards(steward)).hasSize(1);
        assertThat(evolution.cards(outsider)).isEmpty();
        assertThatThrownBy(() -> evolution.confirm(id, outsider))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
        assertThat(evolution.confirm(id, steward).replay().rows())
                .extracting(ReplayReport.Row::verifiedQuery)
                .containsExactlyInAnyOrder("vq_channel_gmv_last_week", "vq_t1");
    }

    private void verified(String id, String query) {
        semantics.update(b ->
                b.putVerifiedQuery(
                        new io.staffos.semantic.model.VerifiedQuery(
                                id,
                                id,
                                id,
                                query,
                                List.of("gmv"),
                                List.of(),
                                "sam",
                                0,
                                clock.instant(),
                                VerifiedQueryStatus.ACTIVE,
                                "t1")));
    }

    private double gmv(String time, String filter) {
        String where = "{\"field\":\"channel\",\"op\":\"" + filter + "\",\"value\":\"线下\"}";
        String query =
                "{\"version\":\"semq/v1\",\"metrics\":[{\"metric\":\"gmv\"}],"
                        + (filter.isEmpty() ? "" : "\"filters\":" + where + ",")
                        + "\"time\":{\"range\":"
                        + time
                        + "}}";
        var r = queries.execute(queries.parser().parse(query), steward);
        return ((Number) r.rows().getFirst().get("gmv")).doubleValue();
    }

    private static String daily(int days, String more) {
        return "{\"version\":\"semq/v1\",\"metrics\":[{\"metric\":\"gmv\"}],"
                + "\"time\":{\"grain\":\"day\",\"range\":"
                + last(days)
                + "}"
                + more
                + "}";
    }

    private static String last(int days) {
        return "{\"relative\":\"last_n_days\",\"n\":" + days + "}";
    }

    private ReplayReport replay(EvolutionService service) {
        String id = service.observe("s1", "以后GMV都不含线下渠道", analyst).getFirst().id();
        return service.confirm(id, steward).replay();
    }

    @Test
    void theReplayAddsUpEveryRowOfALongResult() {
        verified("vq_daily", daily(60, ""));
        double all = gmv(last(60), "");
        double online = gmv(last(60), "ne");
        assertThat(online).isLessThan(all);
        ReplayReport report = replay(evolution);
        assertThat(report.incomplete()).isEmpty();
        assertThat(report.rows())
                .filteredOn(r -> r.verifiedQuery().equals("vq_daily"))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.before()).isCloseTo(all, within(0.01));
                    assertThat(r.after()).isCloseTo(online, within(0.01));
                    assertThat(r.change()).isCloseTo((online - all) / all, within(1e-9));
                });
    }

    @Test
    void aResultThatCannotBeReadInFullIsNotCompared() {
        verified("vq_long", daily(60, ""));
        verified("vq_fits", daily(25, ""));
        verified("vq_top", daily(60, ",\"limit\":5"));
        ReplayReport report =
                replay(new EvolutionService(semantics, reviews, cards, shortResults, clock));
        assertThat(report.incomplete()).containsExactly("vq_long");
        assertThat(report.rows())
                .extracting(ReplayReport.Row::verifiedQuery)
                .contains("vq_fits", "vq_top")
                .doesNotContain("vq_long");
        assertThat(report.maxAbsChange()).isPositive();
    }

    @Test
    void aQueryWithoutACurrentTotalHasNoRelativeChange() {
        verified(
                "vq_empty",
                "{\"version\":\"semq/v1\",\"metrics\":[{\"metric\":\"gmv\"}],"
                    + "\"time\":{\"range\":{\"start\":\"2001-01-01\",\"end\":\"2001-01-07\"}}}");
        ReplayReport report = replay(evolution);
        assertThat(report.rows())
                .filteredOn(r -> r.verifiedQuery().equals("vq_empty"))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.before()).isZero();
                    assertThat(r.change()).isNull();
                });
        // 其他问句照常给出变化幅度。
        assertThat(report.maxAbsChange()).isPositive();
    }

    /** 行数刚好等于上限时已经取全，要参与对比；多一行才算没取完。 */
    @Test
    void aResultThatExactlyFillsTheLimitIsCompared() {
        verified("vq_full", daily(30, ""));
        verified("vq_over", daily(31, ""));
        double all = gmv(last(30), "");
        double online = gmv(last(30), "ne");
        ReplayReport report =
                replay(new EvolutionService(semantics, reviews, cards, shortResults, clock));
        assertThat(report.incomplete()).containsExactly("vq_over");
        assertThat(report.rows())
                .filteredOn(r -> r.verifiedQuery().equals("vq_full"))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.before()).isCloseTo(all, within(0.01));
                    assertThat(r.after()).isCloseTo(online, within(0.01));
                });
    }

    @Test
    void aliasesGoLiveOnConfirmation() {
        List<SettlementCard> cards = evolution.observe("s1", "华东一区就是华东", analyst);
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
        assertThat(evolution.observe("s1", "华东一区就是华东", analyst)).isEmpty();
    }

    @Test
    void cardsFollowTheReviewOfTheirCaliberChange() {
        String id = evolution.observe("s1", "GMV 不算直播", analyst).get(0).id();
        String caliber = evolution.confirm(id, steward).caliber();
        assertThatThrownBy(() -> evolution.reject(id, steward)).hasMessageContaining("待评审的指标变更");

        reviews.states.put(caliber, CaliberReviews.State.DRAFT);
        assertThat(evolution.card(id, steward).status()).isEqualTo(CardStatus.DRAFT);
        assertThatThrownBy(() -> evolution.activate(id, other)).hasMessageContaining("已被处理");

        reviews.states.put(caliber, CaliberReviews.State.GONE);
        assertThat(evolution.card(id, steward).status()).isEqualTo(CardStatus.REJECTED);

        reviews.states.put(caliber, CaliberReviews.State.REVIEW);
        reviews.approve(other, "gmv", caliber);
        assertThat(evolution.cards(steward))
                .extracting(SettlementCard::status)
                .containsExactly(CardStatus.ACTIVE);
        reviews.rollback(other, "gmv", "先恢复");
        assertThat(evolution.card(id, steward).status()).isEqualTo(CardStatus.ROLLED_BACK);
    }

    @Test
    void aResubmittedChangeCannotBeApprovedFromACardThatDescribesAnother() {
        String id = evolution.observe("s1", "GMV 不算直播", analyst).get(0).id();
        String caliber = evolution.confirm(id, steward).caliber();
        var submitted = semantics.current().caliber(caliber).orElseThrow().filters();
        String before = reviews.current("gmv");

        reviews.resubmit(caliber, submitted.subList(0, submitted.size() - 1));
        assertThat(evolution.card(id, other).status()).isEqualTo(CardStatus.REVISED);
        assertThatThrownBy(() -> evolution.activate(id, other)).hasMessageContaining("与卡片不一致");
        assertThatThrownBy(() -> evolution.reject(id, other)).hasMessageContaining("待评审的指标变更");
        assertThat(reviews.current("gmv")).isEqualTo(before);

        // Submitted again as described, the card can be approved.
        reviews.resubmit(caliber, submitted);
        assertThat(evolution.activate(id, other).status()).isEqualTo(CardStatus.ACTIVE);
    }

    @Test
    void anOlderCardCannotRollBackANewerCaliber() {
        String first = evolution.observe("s1", "GMV 不算直播", analyst).get(0).id();
        evolution.confirm(first, steward);
        evolution.activate(first, other);
        String second = evolution.observe("s1", "以后GMV都不含线下渠道", analyst).get(0).id();
        evolution.confirm(second, steward);
        evolution.activate(second, other);

        assertThat(evolution.card(first, steward).status()).isEqualTo(CardStatus.ACTIVE);
        assertThatThrownBy(() -> evolution.rollback(first, steward)).hasMessageContaining("更新的口径");
        assertThat(reviews.current("gmv")).isEqualTo("gmv@v4");
    }

    @Test
    void rejectedCardsStayDecidedForEveryInstance() {
        String id = evolution.observe("s1", "GMV 不算直播", analyst).get(0).id();
        assertThat(evolution.reject(id, steward).status()).isEqualTo(CardStatus.REJECTED);
        var restarted = new EvolutionService(semantics, reviews, cards, queries, clock);
        assertThat(restarted.card(id, steward).status()).isEqualTo(CardStatus.REJECTED);
        assertThatThrownBy(() -> restarted.confirm(id, other)).hasMessageContaining("已被处理");
        assertThat(semantics.current().caliber("gmv@v3")).isEmpty();
    }

    @Test
    void ordinaryMessagesCreateNoCards() {
        assertThat(evolution.observe("s1", "上周各渠道GMV是多少", analyst)).isEmpty();
    }
}

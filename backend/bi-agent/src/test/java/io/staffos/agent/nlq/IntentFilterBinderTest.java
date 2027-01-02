package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.agent.nlq.IntentBindings.TargetDatasets;
import io.staffos.agent.nlq.IntentBindings.VerificationException;
import io.staffos.agent.nlq.SemanticIntent.RowFilter;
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
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

class IntentFilterBinderTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 15);
    private static final SemanticModel MODEL = DemoModel.load(DAY);
    private static final Scope USER = DemoModel.analyst("reader", "华东");
    private static final QueryService QUERIES = warehouse();

    private static QueryService warehouse() {
        var ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:intent_filter;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(ds, DAY);
        var zone = ZoneId.of("Asia/Shanghai");
        var clock = Clock.fixed(DAY.atStartOfDay(zone).toInstant(), zone);
        return new QueryService(
                new InMemorySemanticRepository(MODEL),
                new SemanticCompiler(new PermissionEngine(), new TimeResolver(clock, zone, 1)),
                new JdbcQueryExecutor(Map.of("warehouse", ds)),
                new ResultCache(clock, Duration.ofMinutes(5), 50),
                new ResultStore(50),
                QueryLimits.DEFAULTS,
                ObservationRegistry.NOOP);
    }

    private static IntentFilterBinder.BoundFilters bind(
            SemanticModel model, Turn turn, String text, RowFilter... rows) {
        return bind(model, turn, text, List.of(), rows);
    }

    private static IntentFilterBinder.BoundFilters bind(
            SemanticModel model,
            Turn turn,
            String text,
            List<SemanticIntent.HavingCondition> having,
            RowFilter... rows) {
        return bindMetrics(model, turn, text, List.of("gmv"), having, rows);
    }

    private static IntentFilterBinder.BoundFilters bindMetrics(
            SemanticModel model,
            Turn turn,
            String text,
            List<String> metrics,
            List<SemanticIntent.HavingCondition> having,
            RowFilter... rows) {
        return bindWithLogic(model, turn, text, metrics, having, "AND", rows);
    }

    private static IntentFilterBinder.BoundFilters bindWithLogic(
            SemanticModel model,
            Turn turn,
            String text,
            List<String> metrics,
            List<SemanticIntent.HavingCondition> having,
            String logic,
            RowFilter... rows) {
        var ds = new TargetDatasets(List.of(model.dataset("ds_trade").orElseThrow()), false);
        var spec =
                new SemanticIntent.QuerySpec(
                        "ds_trade",
                        metrics,
                        List.of(),
                        List.of(rows),
                        logic,
                        having,
                        null,
                        List.of(),
                        List.of(),
                        null,
                        false,
                        false);
        var bound =
                IntentFilterBinder.bindAll(
                        text,
                        turn.previous(),
                        spec,
                        ds,
                        metrics.stream().map(k -> model.metric(k).orElseThrow()).toList(),
                        model,
                        USER,
                        QUERIES,
                        null);
        return IntentFilterBinder.inheritFollowUp(
                text, bound, turn, turn.previous() != null, ds, model, USER);
    }

    @Test
    void onlyIntersectsExplicitlySeparateMemberGroups() {
        var first = new RowFilter("channel", "in", List.of("直播", "搜索"), null);
        var second = new RowFilter("channel", "in", List.of("直播", "线下"), null);
        var selected = bind(MODEL, Turn.NEW, "直播和搜索且直播和线下的成交额", first, second);
        assertThat(selected.filters()).containsEntry("channel", List.of("直播"));
        var narrow = new RowFilter("channel", "eq", "直播", null);
        var text = "直播和搜索的进账";
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text, first, narrow))
                .isInstanceOf(VerificationException.class);
        var dim = MODEL.dimension("channel").orElseThrow();
        var open =
                MODEL.toBuilder()
                        .putDimension(
                                new Dimension(
                                        dim.key(),
                                        dim.name(),
                                        dim.synonyms(),
                                        dim.domain(),
                                        dim.type(),
                                        dim.parent(),
                                        List.of()))
                        .build();
        assertThat(bind(open, Turn.NEW, text, first).filters())
                .containsEntry("channel", List.of("直播", "搜索"));
        assertThatThrownBy(() -> bind(open, Turn.NEW, text, narrow))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(open, Turn.NEW, text))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void eachNumericClauseAuthorizesOneSpecificField() {
        String text = "单笔支付金额超过500元的进账";
        var paid = new RowFilter("gmv", "gt", 500, "元");
        var returned = new RowFilter("refund_amount", "gt", 500, "元");
        assertThat(bind(MODEL, Turn.NEW, text, paid).rowLimits())
                .extracting(Extra.RowLimit::field)
                .containsExactly("pay_amount");
        for (var rows : List.of(List.of(returned), List.of(paid, paid), List.of(paid, returned))) {
            assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text, rows.toArray(RowFilter[]::new)))
                    .isInstanceOf(VerificationException.class);
        }
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void nullPredicatesAreRequiredEvenWithoutAnExplicitRowMarker() {
        var empty = new RowFilter("pay_amount", "is_null", null, null);
        var wrong = new RowFilter("refund_amount", "is_null", null, null);
        for (var text : List.of("支付金额为空的进账", "单笔支付金额为空的进账")) {
            assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text))
                    .isInstanceOf(VerificationException.class);
            assertThat(bind(MODEL, Turn.NEW, text, empty).rowLimits())
                    .extracting(Extra.RowLimit::field)
                    .containsExactly("pay_amount");
            assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text, wrong))
                    .isInstanceOf(VerificationException.class);
        }
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, "支付金额不为空的进账", empty))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, "支付金额不为空的进账"))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, "支付金额为空且退款金额为空的进账", empty))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void removalTargetsAreNotNewPredicates() {
        var cond = Map.of("channel", List.of("直播"));
        var base = QuestionFrame.create(List.of("gmv")).filters(cond).build();
        var turn = new Turn(base, null);
        var text = "取消直播筛选";
        assertThat(bind(MODEL, turn, text).filters()).isEmpty();
        var excluded = new Turn(base.edit().filters(Map.of()).excluded(cond).build(), null);
        assertThat(bind(MODEL, excluded, text).excluded()).isEmpty();
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, turn, "取消搜索筛选"))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(
                        () -> bind(MODEL, turn, text, new RowFilter("channel", "eq", "直播", null)))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, turn, "不要取消直播筛选"))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void numericConditionCannotDisappearWhenRowScopeIsImplicit() {
        String text = "支付金额超过500元的记录数";
        var paid = new RowFilter("pay_amount", "gt", 500, "元");
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text))
                .isInstanceOf(VerificationException.class);
        assertThat(bind(MODEL, Turn.NEW, text, paid).rowLimits()).hasSize(1);
        var total =
                new SemanticIntent.HavingCondition(
                        "gmv", "gt", java.math.BigDecimal.valueOf(10000), "元");
        assertThatThrownBy(
                        () -> bind(MODEL, Turn.NEW, "支付金额超过500元，按渠道汇总，成交额超过10000元", List.of(total)))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text, List.of(total)))
                .isInstanceOf(VerificationException.class);
        assertThat(bind(MODEL, Turn.NEW, "各渠道成交额合计超过10000元", List.of(total)).rowLimits()).isEmpty();
    }

    @Test
    void numericDisjunctionCannotBecomeConjunction() {
        var paid = new RowFilter("pay_amount", "gt", 500, "元");
        var returned = new RowFilter("refund_amount", "gt", 100, "元");
        for (String join : List.of("或", "或者", "或是")) {
            var text = "单笔支付金额超过500元" + join + "退款金额超过100元的进账";
            assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text, paid, returned))
                    .isInstanceOf(VerificationException.class);
        }
        assertThat(bind(MODEL, Turn.NEW, "单笔支付金额超过500元且退款金额超过100元的进账", paid, returned).rowLimits())
                .hasSize(2);
    }

    @Test
    void comparesRowAndGroupBoundsInTheirOwnScopes() {
        var paid = new RowFilter("pay_amount", "gt", 500, "元");
        var total = new SemanticIntent.HavingCondition("gmv", "gt", java.math.BigDecimal.ONE, "万元");
        var words = "单笔支付金额超过500元，按渠道汇总，成交额超过10000元";
        assertThat(bind(MODEL, Turn.NEW, words, List.of(total), paid).rowLimits()).hasSize(1);
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, words, paid))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, words, List.of(total, total), paid))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() ->
                        bind(MODEL, Turn.NEW, words.replace("10000", "1000"), List.of(total), paid))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() ->
                        bind(
                                MODEL,
                                Turn.NEW,
                                words,
                                List.of(total),
                                paid,
                                new RowFilter("pay_amount", "gt", 10000, "元")))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void explicitReversalDoesNotAlsoKeepAnOppositeFilter() {
        var original =
                QuestionFrame.create(List.of("gmv"))
                        .filters(Map.of("channel", List.of("直播")))
                        .build();
        var exclude = new RowFilter("channel", "ne", "直播", null);
        var include = new RowFilter("channel", "eq", "直播", null);
        var negative = bind(MODEL, new Turn(original, null), "改为排除直播的进账", exclude);
        assertThat(negative.filters()).isEmpty();
        assertThat(negative.excluded()).containsEntry("channel", List.of("直播"));
        var blocked =
                original.edit()
                        .filters(Map.of())
                        .excluded(Map.of("channel", List.of("直播", "搜索")))
                        .build();
        var positive = bind(MODEL, new Turn(blocked, null), "改为只看直播的进账", include);
        assertThat(positive.filters()).containsEntry("channel", List.of("直播"));
        assertThat(positive.excluded()).containsEntry("channel", List.of("搜索"));
        assertThatThrownBy(() -> bind(MODEL, new Turn(original, null), "同时排除直播的进账", exclude))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void extraExclusionKeepsTheOriginalInclusionForUndo() {
        var allowed = Map.of("channel", List.of("直播", "搜索"));
        var origin = QuestionFrame.create(List.of("gmv")).filters(allowed).build();
        var result =
                bind(
                        MODEL,
                        new Turn(origin, null),
                        "如果不算直播还剩多少进账",
                        new RowFilter("channel", "ne", "直播", null));
        assertThat(result.filters()).isEqualTo(allowed);
        assertThat(result.excluded()).containsEntry("channel", List.of("直播"));
    }

    @Test
    void verifiesEachNullCheckIndependently() {
        String text = "支付金额为空且退款金额为空的进账";
        var paid = new RowFilter("pay_amount", "is_null", null, null);
        var returned = new RowFilter("refund_amount", "is_null", null, null);
        assertThat(bind(MODEL, Turn.NEW, text, paid, returned).rowLimits())
                .extracting(Extra.RowLimit::field)
                .containsExactlyInAnyOrder("pay_amount", "refund_amount");
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text, paid, paid))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void sameUnitIsNotEvidenceThatAThresholdTargetsTheRightMetric() {
        var paid =
                new SemanticIntent.HavingCondition(
                        "gmv", "gt", java.math.BigDecimal.valueOf(10000), "元");
        var refund =
                new SemanticIntent.HavingCondition(
                        "refund_amount", "gt", java.math.BigDecimal.valueOf(10000), "元");
        var upper =
                new SemanticIntent.HavingCondition(
                        "gmv", "lt", java.math.BigDecimal.valueOf(20000), "元");
        var both = List.of("gmv", "refund_amount");
        String text = "各渠道成交额与退款金额，退款金额合计超过10000元";
        assertThatThrownBy(() -> bindMetrics(MODEL, Turn.NEW, text, both, List.of(paid)))
                .isInstanceOf(VerificationException.class);
        assertThat(bindMetrics(MODEL, Turn.NEW, text, both, List.of(refund)).rowLimits()).isEmpty();
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, "各渠道成交额合计超过10000元", List.of(paid, upper)))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, "各渠道成交额合计", List.of(paid)))
                .isInstanceOf(VerificationException.class);
        assertThat(
                        bind(MODEL, Turn.NEW, "各渠道成交额合计超过10000元且成交额低于20000元", List.of(paid, upper))
                                .rowLimits())
                .isEmpty();
    }

    @Test
    void replacingNullWithNumericBoundsDoesNotKeepIncompatibleFilters() {
        var empty = new RowFilter("pay_amount", "is_null", null, null);
        var paid = new RowFilter("pay_amount", "gt", 500, "元");
        var prior = rows("支付金额为空的进账", empty);
        var edited = bind(MODEL, prior, "改为单笔支付金额超过500元的进账", paid);
        assertThat(edited.rowLimits()).extracting(Extra.RowLimit::op).containsExactly("gt");
        assertThatThrownBy(() -> bind(MODEL, prior, "且单笔支付金额超过500元的进账", paid))
                .isInstanceOf(VerificationException.class);
        var numeric = rows("支付金额超过500元的进账", paid);
        assertThat(bind(MODEL, numeric, "改为支付金额为空的进账", empty).rowLimits())
                .extracting(Extra.RowLimit::op)
                .containsExactly("is_null");
    }

    @Test
    void numericRemovalMustHaveExactlyOneTarget() {
        var paid = new RowFilter("pay_amount", "gt", 500, "元");
        var refund = new RowFilter("refund_amount", "gt", 500, "元");
        var prior = rows("单笔支付金额超过500元且退款金额超过500元的进账", paid, refund);
        assertThatThrownBy(() -> bind(MODEL, prior, "取消500的筛选"))
                .isInstanceOf(VerificationException.class);
        assertThat(bind(MODEL, rows("单笔支付金额超过500元的进账", paid), "取消500的筛选").rowLimits()).isEmpty();
    }

    private static Turn rows(String text, RowFilter... filters) {
        var limits = bind(MODEL, Turn.NEW, text, filters).rowLimits();
        return new Turn(
                QuestionFrame.create(List.of("gmv")).extra(Extra.NONE.withRows(limits)).build(),
                null);
    }

    @Test
    void explicitlyAddedBoundsCannotWidenThePreviousWindow() {
        var high = new RowFilter("pay_amount", "gt", 500, "元");
        var low = new RowFilter("pay_amount", "gt", 100, "元");
        var initial = rows("单笔支付金额超过500元的进账", high);
        assertThat(bind(MODEL, initial, "且单笔支付金额超过100元", low).rowLimits())
                .extracting(Extra.RowLimit::value)
                .containsExactlyInAnyOrder(
                        java.math.BigDecimal.valueOf(100), java.math.BigDecimal.valueOf(500));
        assertThat(bind(MODEL, initial, "改为单笔支付金额超过100元", low).rowLimits())
                .extracting(Extra.RowLimit::value)
                .containsExactly(java.math.BigDecimal.valueOf(100));
    }

    @Test
    void extraExclusionsAreCumulativeAndReplacementIsExplicit() {
        var original =
                QuestionFrame.create(List.of("gmv"))
                        .excluded(Map.of("channel", List.of("直播")))
                        .build();
        var turn = new Turn(original, null);
        var exclude = new RowFilter("channel", "ne", "搜索", null);
        assertThat(bind(MODEL, turn, "再排除搜索的进账", exclude).excluded().get("channel"))
                .containsExactlyInAnyOrder("直播", "搜索");
        assertThat(bind(MODEL, turn, "改为排除搜索的进账", exclude).excluded().get("channel"))
                .containsExactly("搜索");
    }

    @Test
    void replacementIsLocalToTheEditedCondition() {
        var high = new RowFilter("pay_amount", "gt", 500, "元");
        var low = new RowFilter("pay_amount", "gt", 100, "元");
        var turn = rows("单笔支付金额超过500元的进账", high);
        var search = new RowFilter("channel", "eq", "搜索", null);
        var result = bind(MODEL, turn, "渠道改为搜索，且单笔支付金额超过100元", search, low);
        assertThat(result.rowLimits())
                .extracting(Extra.RowLimit::value)
                .containsExactlyInAnyOrder(
                        java.math.BigDecimal.valueOf(100), java.math.BigDecimal.valueOf(500));
        assertThat(result.filters()).containsEntry("channel", List.of("搜索"));
    }

    @Test
    void orCannotReplaceAnOlderConjunctionSharingOnlyAKey() {
        var prev =
                QuestionFrame.create(List.of("gmv"))
                        .filters(Map.of("channel", List.of("直播")))
                        .build();
        var search = new RowFilter("channel", "eq", "搜索", null);
        var area = new RowFilter("area", "eq", "华东", null);
        var text = "在原筛选基础上，仅保留搜索或华东的进账";
        assertThat(
                        bindWithLogic(
                                        MODEL,
                                        Turn.NEW,
                                        text,
                                        List.of("gmv"),
                                        List.of(),
                                        "OR",
                                        search,
                                        area)
                                .either())
                .isTrue();
        assertThatThrownBy(() ->
                        bindWithLogic(
                                MODEL,
                                new Turn(prev, null),
                                text,
                                List.of("gmv"),
                                List.of(),
                                "OR",
                                search,
                                area))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void scopeIsNotChosenByTheCandidate() {
        var row = new RowFilter("gmv", "gt", 10000, "元");
        var total =
                new SemanticIntent.HavingCondition(
                        "gmv", "gt", java.math.BigDecimal.valueOf(10000), "元");
        var grouped = "各渠道成交额超过10000元";
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, grouped, row))
                .isInstanceOf(VerificationException.class);
        assertThat(bind(MODEL, Turn.NEW, grouped, List.of(total)).rowLimits()).isEmpty();
        var ambiguous = "成交额超过10000元";
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, ambiguous, row))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, ambiguous, List.of(total)))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void explicitReplacementMayReverseTheDirection() {
        var prior = rows("单笔支付金额超过500元的进账", new RowFilter("pay_amount", "gt", 500, "元"));
        var lower = new RowFilter("pay_amount", "lt", 100, "元");
        assertThat(bind(MODEL, prior, "改为单笔支付金额低于100元的进账", lower).rowLimits())
                .extracting(Extra.RowLimit::op)
                .containsExactly("lt");
        assertThat(
                        bind(
                                        MODEL,
                                        prior,
                                        "且单笔支付金额低于1000元的进账",
                                        new RowFilter("pay_amount", "lt", 1000, "元"))
                                .rowLimits())
                .extracting(Extra.RowLimit::op)
                .containsExactlyInAnyOrder("lt", "gt");
    }

    @Test
    void cannotGuessWhichOfSeveralNumericClausesReplacesAPriorCondition() {
        var prior = rows("单笔支付金额超过500元的进账", new RowFilter("pay_amount", "gt", 500, "元"));
        var lower = new RowFilter("pay_amount", "lt", 100, "元");
        var refund = new RowFilter("refund_amount", "gt", 200, "元");
        for (var text :
                List.of("改为单笔支付金额低于100元，且单笔退款金额超过200元", "单笔退款金额超过200元，支付金额改为单笔支付金额低于100元")) {
            assertThatThrownBy(() -> bind(MODEL, prior, text, lower, refund))
                    .isInstanceOf(VerificationException.class);
        }
        var unchanged =
                bind(
                        MODEL,
                        prior,
                        "单笔支付金额低于1000元，且单笔退款金额超过200元",
                        new RowFilter("pay_amount", "lt", 1000, "元"),
                        refund);
        assertThat(unchanged.rowLimits()).hasSize(3);
    }

    @Test
    void contradictoryDirectionIsNotAnUnconstrainedNumber() {
        for (String text : List.of("支付金额超过500元以下的记录数", "单笔支付金额低于500元以上的进账", "各渠道成交额合计超过500元以下")) {
            assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text))
                    .isInstanceOf(VerificationException.class);
        }
        assertThat(bind(MODEL, Turn.NEW, "近7天各渠道进账").rowLimits()).isEmpty();
        var paid = new RowFilter("pay_amount", "gte", 500, "元");
        assertThat(bind(MODEL, Turn.NEW, "单笔支付金额在500元以上的进账", paid).rowLimits()).hasSize(1);
    }

    @Test
    void spokenZeroRequiresItsOwnValueFieldAndDirection() {
        var text = "支付金额为零的记录数";
        var zero = new RowFilter("pay_amount", "eq", 0, "元");
        var notZero = new RowFilter("pay_amount", "ne", 0, "元");
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text))
                .isInstanceOf(VerificationException.class);
        assertThat(bind(MODEL, Turn.NEW, text, zero).rowLimits())
                .extracting(Extra.RowLimit::op)
                .containsExactly("eq");
        assertThat(bind(MODEL, Turn.NEW, "单笔支付金额不为零的记录数", notZero).rowLimits())
                .extracting(Extra.RowLimit::op)
                .containsExactly("ne");
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, text, notZero))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() ->
                        bind(MODEL, Turn.NEW, text, new RowFilter("pay_amount", "eq", 1, "元")))
                .isInstanceOf(VerificationException.class);
        assertThatThrownBy(() -> bind(MODEL, Turn.NEW, "单笔支付金额为零点五元的记录数", zero))
                .isInstanceOf(VerificationException.class);
    }

    @Test
    void removalMustBeAffirmativeAndSpecificToTheCondition() {
        var prev =
                QuestionFrame.create(List.of("gmv"))
                        .filters(Map.of("channel", List.of("直播")))
                        .build();
        var turn = new Turn(prev, null);
        assertThatThrownBy(() -> bind(MODEL, turn, "不要取消所有筛选"))
                .isInstanceOf(VerificationException.class);
        assertThat(bind(MODEL, turn, "取消所有筛选").filters()).isEmpty();
        assertThat(bind(MODEL, turn, "移除排名限制").filters()).isEqualTo(prev.filters());
        assertThat(IntentFilterBinder.hasHavingDropCue("移除排名限制")).isFalse();
        assertThat(IntentFilterBinder.hasOrderDropCue("移除排名限制")).isTrue();
        assertThat(IntentFilterBinder.hasGroupDropCue("改看订单数合计，分组不变")).isFalse();
    }
}

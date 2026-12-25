package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.nlq.HintResolver;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Hint;
import io.staffos.semantic.model.Hint.Measure;
import io.staffos.semantic.model.Hint.Topic;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class HintResolverTest {
    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL = F.semantics.current();
    private static final Scope USER = DemoModel.steward("sam");
    private static final Hint REFUND =
            hint("t1", "refund_amount", Measure.AMOUNT, "退款说明", "退货", "退货款", "流水");
    private static final Hint STOCK = hint("t1", "stock_qty", Measure.ITEMS, "结存说明", "结存");
    private static final HintResolver RESOLVER =
            new HintResolver(List.of(REFUND, STOCK), F.queries);

    private static Hint hint(
            String tenant, String key, Measure measure, String reason, String... words) {
        var m = MODEL.metric(key).orElseThrow();
        return new Hint(
                tenant,
                m.domain(),
                key,
                measure,
                List.of(words),
                new Hint.EvidenceRef("demo", m.defaultCaliber(), reason),
                null);
    }

    private static Hint topic(Hint entry, Topic type) {
        return new Hint(
                entry.tenant(),
                entry.domain(),
                entry.metric(),
                entry.measure(),
                entry.phrases(),
                entry.evidence(),
                type);
    }

    private static final HintResolver COMPOSED =
            new HintResolver(
                    List.of(
                            topic(REFUND, Topic.REFUND),
                            topic(STOCK, Topic.STOCK),
                            topic(hint("t1", "gmv", Measure.AMOUNT, "销售金额说明", "货币收入"), Topic.TRADE),
                            topic(
                                    hint("t1", "order_cnt", Measure.ORDERS, "单数说明", "笔数合计"),
                                    Topic.TRADE),
                            topic(
                                    hint("t1", "pay_cvr", Measure.RATE, "转化说明", "付费转化"),
                                    Topic.CONVERSION)),
                    F.queries);

    @Test
    void selectsByTopicAndUnitWithoutSwallowingConditions() {
        String q = "上周各渠道卖出几单，不含线下";
        var result = COMPOSED.resolve(original(q), q, MODEL, USER);
        assertThat(result.status()).isEqualTo(HintResolver.Status.COMPOSED);
        assertThat(result.reply().questions(q)).containsExactly("上周各渠道订单数，不含线下");
        assertThat(result.reply().question()).contains("单数说明").doesNotContain("销售金额说明");
        String trade = "上月各省份做了多少生意";
        assertThat(COMPOSED.resolve(original(trade), trade, MODEL, USER).reply().questions(trade))
                .containsExactlyInAnyOrder("上月各省份GMV", "上月各省份订单数");
    }

    @Test
    void conversionRequiresBothPopulationAndOutcome() {
        for (String q : List.of("上周到访客户里有几成付过钱", "昨天访客购买的比例", "上月访问用户付款百分比")) {
            var d = COMPOSED.resolve(original(q), q, MODEL, USER);
            assertThat(d.status()).as(q).isEqualTo(HintResolver.Status.COMPOSED);
            assertThat(d.reply().options())
                    .extracting(ParseOutcome.Clarify.Option::label)
                    .containsExactly("支付转化率");
        }
        for (String q : List.of("访客里有几成复购", "付款几成", "访客付了多少钱", "访客中有几人付过钱", "各渠道访客下单比例的占比")) {
            assertThat(COMPOSED.resolve(original(q), q, MODEL, USER).reply().options())
                    .as(q)
                    .isEmpty();
        }
    }

    @Test
    void unknownOrConflictingQualifiersCannotBeSilentlyRewritten() {
        for (String q :
                List.of(
                        "昨天新客退了多少元",
                        "昨天退给买家多少元和几件",
                        "昨天没卖出几单",
                        "上周各渠道余下几件",
                        "昨天各省份卖掉几单和退给顾客多少钱",
                        "上周未支付的交易总额",
                        "本月平均每人卖了几单",
                        "昨天免税店铺做了多少生意",
                        "卖出几单卖出几单")) {
            var decision = COMPOSED.resolve(original(q), q, MODEL, USER);
            assertThat(decision.reply().options()).as(q).isEmpty();
        }
    }

    @Test
    void noAccessNoTopicOrExpiredEvidenceHasNoEffect() {
        String q = "昨天退给顾客多少元";
        var source = original(q);
        var other =
                new Scope(
                        "another", "w1", "sam", USER.roles(), USER.attributes(), USER.clearance());
        assertThat(COMPOSED.resolve(source, q, MODEL, other).reply()).isSameAs(source);
        assertThat(COMPOSED.resolve(source, q, MODEL, DemoModel.guest("v")).reply())
                .isSameAs(source);
        assertThat(
                        COMPOSED.resolve(
                                        source,
                                        q,
                                        DatasetLimits.limitTo(MODEL, List.of("ds_inventory")),
                                        USER)
                                .reply())
                .isSameAs(source);
        assertThat(RESOLVER.resolve(source, q, MODEL, USER).reply()).isSameAs(source);
        var wrong =
                new Hint(
                        "t1",
                        "trade",
                        "refund_amount",
                        Measure.AMOUNT,
                        List.of("退款"),
                        new Hint.EvidenceRef("受限来源", "refund_amount@v0", "过期说明"),
                        Topic.REFUND);
        assertThat(
                        new HintResolver(List.of(wrong), F.queries)
                                .resolve(source, q, MODEL, USER)
                                .reply())
                .isSameAs(source);
    }

    @Test
    void failedTransactionsAndUnrelatedStockAreNotOffered() {
        String q = "昨天没成交的单有多少";
        var orders =
                new ParseOutcome.Clarify(
                        "选择", "append", q, List.of(new ParseOutcome.Clarify.Option("订单数", "订单数")));
        assertThat(COMPOSED.resolve(orders, q, MODEL, USER).reply().options()).isEmpty();
        String sold = "昨天卖出几件";
        var stock =
                new ParseOutcome.Clarify(
                        "选择",
                        "append",
                        sold,
                        List.of(new ParseOutcome.Clarify.Option("期末库存", "期末库存")));
        var limited = DatasetLimits.limitTo(MODEL, List.of("ds_inventory"));
        assertThat(COMPOSED.resolve(stock, sold, limited, USER).reply().options()).isEmpty();
    }

    @Test
    void vectorMayOnlyProposeAuthorizedMeaningAfterCheckingTheRewrittenQuery() {
        String q = "上周各渠道原路退给顾客的钱";
        var base = original(q);
        var prior = new HintResolver.Decision(HintResolver.Status.UNCHANGED, base);
        var hit =
                COMPOSED.vectorFallback(
                        prior,
                        q,
                        MODEL,
                        USER,
                        (span, visible) -> {
                            assertThat(span).isEqualTo("原路退给顾客的钱");
                            assertThat(visible).extracting(Hint::metric).contains("refund_amount");
                            return new HintResolver.VectorMatch(true, "refund_amount");
                        });
        assertThat(hit.status()).isEqualTo(HintResolver.Status.VECTOR);
        assertThat(hit.reply().questions(q)).containsExactly("上周各渠道退款金额");
        assertThat(hit.reply().question()).contains("上周各渠道退款金额", "退款说明");
        var noAccess =
                COMPOSED.vectorFallback(
                        prior,
                        q,
                        MODEL,
                        DemoModel.guest("guest"),
                        (span, visible) -> {
                            throw new AssertionError("不可见金额不应送检");
                        });
        assertThat(noAccess).isSameAs(prior);
        var mismatch =
                COMPOSED.vectorFallback(
                        prior,
                        q,
                        MODEL,
                        USER,
                        (span, visible) -> new HintResolver.VectorMatch(true, "order_cnt"));
        assertThat(mismatch.status()).isEqualTo(HintResolver.Status.VECTOR_ABSTAIN);
        assertThat(mismatch.reply().options()).isEmpty();
        assertThat(
                        COMPOSED.vectorFallback(
                                prior,
                                q,
                                MODEL,
                                USER,
                                (span, visible) -> HintResolver.VectorMatch.unavailable()))
                .isSameAs(prior);
    }

    @Test
    void vectorsCannotOverrideExplicitConditionsOrResolveUnrelatedUnits() {
        for (String q :
                List.of(
                        "昨天新客被退回了多少钱",
                        "上周顾客的手机号",
                        "上周卖出几单和多少件",
                        "上周退给顾客多少钱，不含华东",
                        "昨天退款金额",
                        "上周退货款")) {
            var first = COMPOSED.resolve(original(q), q, MODEL, USER);
            var next =
                    COMPOSED.vectorFallback(
                            first,
                            q,
                            MODEL,
                            USER,
                            (span, visible) -> {
                                throw new AssertionError("不应调用向量模型 " + q);
                            });
            assertThat(next.status()).isNotEqualTo(HintResolver.Status.VECTOR);
        }
        String stock = "昨天各渠道还压着几件现货";
        var prior = new HintResolver.Decision(HintResolver.Status.UNCHANGED, original(stock));
        var blocked =
                COMPOSED.vectorFallback(
                        prior,
                        stock,
                        MODEL,
                        USER,
                        (span, visible) -> new HintResolver.VectorMatch(true, "stock_qty"));
        assertThat(blocked.reply().options()).isEmpty();
    }

    @Test
    void configuredTermsHavePriority() {
        String q = "上周退货款";
        assertThat(COMPOSED.resolve(original(q), q, MODEL, USER))
                .isEqualTo(RESOLVER.resolve(original(q), q, MODEL, USER));
    }

    private static ParseOutcome.Clarify original(String question) {
        return new ParseOutcome.Clarify("请选择", "append", question, List.of());
    }

    @Test
    void confirmsOnlyTheSpanPreservingTimeGroupingAndExclusions() {
        String q = "上周各渠道退货款，不含线下";
        var d = RESOLVER.resolve(original(q), q, MODEL, USER);
        assertThat(d.status()).isEqualTo(HintResolver.Status.AMBIGUOUS);
        assertThat(d.reply().question())
                .contains("退款说明")
                .doesNotContain("demo", "@v1", "refund_amount");
        assertThat(d.reply().questions(q)).containsExactly("上周各渠道退款金额，不含线下");
        var turn = new Turn(null, new Turn.Choice("replace", d.reply().text(), "退款金额", "退款金额"));
        var chosen =
                (ParseOutcome.Understood)
                        F.rules.parse(d.reply().questions(q).getFirst(), MODEL, USER, turn);
        assertThat(chosen.frame().range()).isEqualTo("last_week");
        assertThat(chosen.frame().dimensions()).containsExactly("channel");
        assertThat(chosen.frame().excluded()).containsEntry("channel", List.of("线下"));
    }

    @Test
    void multipleMeaningsAreFilteredByUnitAndTenant() {
        var orders = hint("t1", "order_cnt", Measure.ORDERS, "笔数说明", "流水");
        var other = hint("other", "gmv", Measure.AMOUNT, "另一租户", "流水");
        var resolver = new HintResolver(List.of(orders, REFUND, other), F.queries);
        var all = resolver.resolve(original("流水"), "流水", MODEL, USER);
        assertThat(all.reply().options())
                .extracting(ParseOutcome.Clarify.Option::label)
                .containsExactly("订单数", "退款金额");
        assertThat(all.reply().question()).doesNotContain("另一租户");
        var restricted = resolver.resolve(original("流水"), "流水", MODEL, DemoModel.guest("g"));
        assertThat(restricted.reply().question()).doesNotContain("退款", "另一租户");
        assertThat(restricted.reply().options()).hasSize(1);
        var tenant =
                new Scope("other", "w1", "sam", USER.roles(), USER.attributes(), USER.clearance());
        assertThat(resolver.resolve(original("流水"), "流水", MODEL, tenant).reply().question())
                .contains("另一租户")
                .doesNotContain("退款说明", "笔数说明");
    }

    @Test
    void conflictsDoNotFallBackToUnsafeChoices() {
        for (String q :
                List.of(
                        "退货了几件", "退货占比", "退货率", "退货款和结存", "退货退货", "上周各渠道结存", "新客退货", "退货金额和件数",
                        "退货仅新客")) {
            var d = RESOLVER.resolve(original(q), q, MODEL, USER);
            assertThat(d.status())
                    .as(q)
                    .isIn(HintResolver.Status.PARTIAL, HintResolver.Status.UNRESOLVED);
            assertThat(d.reply().options()).as(q).isEmpty();
        }
    }

    @Test
    void phrasesCannotSwallowFiltersOrTime() {
        for (String word : List.of("华东退货", "上周退货")) {
            var unsafe = hint("t1", "refund_amount", Measure.AMOUNT, "错误配置", word);
            var resolver = new HintResolver(List.of(unsafe), F.queries);
            assertThat(resolver.resolve(original(word), word, MODEL, USER).reply().options())
                    .isEmpty();
        }
    }

    @Test
    void staleAndInaccessibleTargetsCannotChangeTheOriginal() {
        var stale =
                MODEL.toBuilder()
                        .putMetric(
                                MODEL.metric("refund_amount")
                                        .orElseThrow()
                                        .withDefaultCaliber("refund_amount@v2"))
                        .build();
        var limited = DatasetLimits.limitTo(MODEL, List.of("ds_inventory"));
        var original = original("退货");
        for (var model : List.of(stale, limited)) {
            assertThat(RESOLVER.resolve(original, "退货", model, USER).reply()).isSameAs(original);
        }
        assertThat(RESOLVER.resolve(original, "退货", MODEL, DemoModel.guest("g")).reply())
                .isSameAs(original);
        var bad = hint("t1", "refund_amount", Measure.ITEMS, "单位不一致", "退货");
        assertThat(
                        new HintResolver(List.of(bad), F.queries)
                                .resolve(original, "退货", MODEL, USER)
                                .reply())
                .isSameAs(original);
        var choice = new ParseOutcome.Clarify("选维度", "value", "退货", List.of());
        assertThat(RESOLVER.resolve(choice, "退货", MODEL, USER).reply()).isSameAs(choice);
    }

    @Test
    void termsAreNormalizedImmutableAndLiteral() {
        var words = new ArrayList<>(List.of(" ＡＢＣ ", "abc"));
        var hint =
                new Hint(
                        "t1",
                        "trade",
                        "refund_amount",
                        Measure.AMOUNT,
                        words,
                        REFUND.evidence(),
                        null);
        words.clear();
        assertThat(hint.phrases()).containsExactly("abc");
        assertThatThrownBy(() -> hint("t1", "refund_amount", Measure.AMOUNT, "说明", "退款.*"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

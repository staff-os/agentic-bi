package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** 覆盖大模型结构化语义意图生成与确定性证据/安全核验全链路。 */
class SemanticIntentParsingTest {
    private static final AgentFixture F = new AgentFixture();
    private final RuleBasedQuestionParser rules =
            new RuleBasedQuestionParser(() -> AgentFixture.ANCHOR);
    private final Scope alice = DemoModel.steward("alice");

    @Test
    void structuredIntentAnswersUnfamiliarPrefixesAndEnglishQueriesWithoutRegexRejection() {
        var llm =
                new LlmQuestionParser(
                        (system, user) -> {
                            assertThat(system)
                                    .contains("授权语义目录")
                                    .contains("ds_trade")
                                    .contains("gmv：GMV");
                            return """
                            {
                              "status": "EXECUTABLE",
                              "follow_up": false,
                              "intent": {
                                "dataset": "ds_trade",
                                "metrics": ["gmv"],
                                "dimensions": ["channel"],
                                "time": {"explicit": true, "start": "2026-11-01", "end": "2026-11-30"},
                                "order_by": [{"field": "gmv", "desc": true}]
                              }
                            }
                            """;
                        },
                        F.queries,
                        rules);

        var en =
                llm.parse(
                        "What was the total GMV by channel in November 2026?",
                        F.semantics.current(),
                        alice);
        assertThat(en).isInstanceOf(ParseOutcome.Understood.class);
        var u = (ParseOutcome.Understood) en;
        assertThat(u.source()).isEqualTo("model");
        assertThat(u.query().metrics().getFirst().metric()).isEqualTo("gmv");
        assertThat(u.query().dimensions().getFirst().dimension()).isEqualTo("channel");
        assertThat(u.query().time().range().start()).hasToString("2026-11-01");
        assertThat(u.query().time().range().end()).hasToString("2026-11-30");
        assertThat(u.query().orderBy()).hasSize(1);
        assertThat(u.query().limit()).isNull();
        // 追问帧可无损持久化与恢复
        assertThat(QuestionFrame.fromMap(u.frame().toMap()).toQuery()).isEqualTo(u.query());
    }

    @Test
    void distinguishesRowLevelNumericFilterAndGroupHavingThreshold() {
        var rowLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "dimensions": ["channel"],
                                    "row_filters": [{"field": "gmv", "op": "gt", "value": 500}],
                                    "time": {"explicit": true, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var rowOutcome =
                (ParseOutcome.Understood)
                        rowLlm.parse("本月只看单笔支付金额大于500的记录，按渠道汇总GMV", F.semantics.current(), alice);
        assertThat(rowOutcome.source()).isEqualTo("model");
        assertThat(rowOutcome.query().filters()).isNotNull();
        assertThat(rowOutcome.query().having()).isNull();
        assertThat(rowOutcome.frame().extra().rows()).hasSize(1);
        assertThat(QuestionFrame.fromMap(rowOutcome.frame().toMap()).toQuery())
                .isEqualTo(rowOutcome.query());

        var havingLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "dimensions": ["channel"],
                                    "having": [{"field": "gmv", "op": "gt", "value": 10000}],
                                    "time": {"explicit": true, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var havingOutcome =
                (ParseOutcome.Understood)
                        havingLlm.parse(
                                "本月按渠道统计GMV合计，只保留总额大于10000的渠道", F.semantics.current(), alice);
        assertThat(havingOutcome.source()).isEqualTo("model");
        assertThat(havingOutcome.query().having()).isNotNull();
        assertThat(havingOutcome.frame().thresholds()).hasSize(1);
    }

    @Test
    void rejectsHallucinatedFilterValueAndRepairsWithCatalogFeedback() {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> repairPrompt = new AtomicReference<>();
        var llm =
                new LlmQuestionParser(
                        (system, user) -> {
                            if (calls.incrementAndGet() == 1) {
                                return """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "row_filters": [{"field": "area", "op": "eq", "value": "火星区"}],
                                    "time": {"explicit": true, "range": "last_week"}
                                  }
                                }
                                """;
                            }
                            repairPrompt.set(user);
                            return """
                            {
                              "status": "EXECUTABLE",
                              "intent": {
                                "dataset": "ds_trade",
                                "metrics": ["gmv"],
                                "row_filters": [{"field": "area", "op": "eq", "value": "华东"}],
                                "time": {"explicit": true, "range": "last_week"}
                              }
                            }
                            """;
                        },
                        F.queries,
                        rules);

        var outcome =
                (ParseOutcome.Understood) llm.parse("上周华东成交额是多少", F.semantics.current(), alice);
        assertThat(calls).hasValue(2);
        assertThat(repairPrompt.get()).contains("火星区").contains("华东");
        assertThat(outcome.frame().filters()).containsEntry("area", List.of("华东"));
    }

    @Test
    void structuredClarifyAndUnsupportedFilterOutUnauthorizedCandidates() {
        var analyst = DemoModel.analyst("a", "华东");
        var llm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "CLARIFY",
                                  "reason": "AMBIGUOUS_METRIC",
                                  "clarification": "问题中的指标含义不明确，请明确要统计哪一项。",
                                  "candidates": ["gmv", "stock_qty", "refund_amount"]
                                }
                                """,
                        F.queries,
                        rules);

        var outcome = llm.parse("本月经营金额是多少", F.semantics.current(), analyst);
        assertThat(outcome).isInstanceOf(ParseOutcome.Clarify.class);
        var c = (ParseOutcome.Clarify) outcome;
        assertThat(c.kind()).isEqualTo("revise");
        assertThat(c.question())
                .contains("GMV")
                .contains("退款金额")
                .doesNotContain("期末库存")
                .doesNotContain("stock_qty");
    }

    @Test
    void forbidsHallucinatingTimeRangeWhenQuestionOmitsTime() {
        var llm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "time": {"explicit": true, "range": "last_week"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var outcome = (ParseOutcome.Understood) llm.parse("GMV是多少", F.semantics.current(), alice);
        // 模型幻觉补时间被拒后安全回退到规则结果（无时间范围）
        assertThat(outcome.source()).isEqualTo("rule");
        assertThat(outcome.query().time()).isNull();
    }

    @Test
    void structuredFollowUpSupportsMetricSwapAndBlocksUnaskedTimeMutation() {
        var prev =
                ((ParseOutcome.Understood) rules.parse("本月按渠道汇总GMV", F.semantics.current(), alice))
                        .frame();
        var swapLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "dimensions": ["channel"],
                                    "time": {"explicit": true, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var swapped =
                (ParseOutcome.Understood)
                        swapLlm.parse(
                                "改看订单数合计，分组不变", F.semantics.current(), alice, new Turn(prev, null));
        assertThat(swapped.source()).isEqualTo("model");
        assertThat(swapped.frame().metrics()).containsExactly("order_cnt");
        assertThat(swapped.frame().dimensions()).containsExactly("channel");
        assertThat(swapped.frame().range()).isEqualTo("this_month");
        assertThat(swapped.followUp()).isNotNull();

        // 追问未提时间变更时，模型私自把 this_month 改成 last_month 必须被拒绝
        var rogueTime =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "dimensions": ["channel"],
                                    "time": {"explicit": true, "range": "last_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var rejected =
                rogueTime.parse("改看订单数合计，分组不变", F.semantics.current(), alice, new Turn(prev, null));
        if (rejected instanceof ParseOutcome.Understood u) {
            assertThat(u.frame().range()).isNotEqualTo("last_month");
        }
    }

    @Test
    void freeTextRemarksColumnIsNotDumpedInPrompt() {
        SemanticModel base = F.semantics.current();
        Dimension remarks =
                new Dimension(
                        "trade_remarks",
                        "备注",
                        List.of("remarks"),
                        "trade",
                        DimensionType.NORMAL,
                        null,
                        List.of(new Dimension.DimensionValue("演出加急", List.of())));
        Dataset ds = base.dataset("ds_trade").orElseThrow();
        List<DatasetField> fields = new ArrayList<>(ds.fields());
        fields.add(
                new DatasetField(
                        "remarks_col",
                        ds.baseAlias() + ".remarks",
                        "VARCHAR",
                        SemanticType.DIMENSION,
                        0,
                        "trade_remarks",
                        "备注",
                        List.of(ds.baseAlias())));
        Dataset updated =
                new Dataset(
                        ds.key(),
                        ds.name(),
                        ds.domain(),
                        ds.type(),
                        ds.grain(),
                        ds.dataSource(),
                        ds.baseTable(),
                        ds.baseAlias(),
                        ds.joins(),
                        ds.timeField(),
                        ds.freshnessSla(),
                        fields,
                        ds.baseSql(),
                        null);
        SemanticModel withRemarks =
                base.toBuilder().putDimension(remarks).putDataset(updated).build();

        AtomicReference<String> prompt = new AtomicReference<>();
        new LlmQuestionParser(
                        (s, u) -> {
                            prompt.set(s);
                            return "{\"status\":\"CLARIFY\",\"reason\":\"OTHER\",\"clarification\":\"ok\"}";
                        },
                        F.queries,
                        rules)
                .parse("本月演出成交额", withRemarks, alice);

        assertThat(prompt.get()).contains("自由文本备注列").doesNotContain("演出加急");
    }

    @Test
    void intentRouterHandlesMultiClauseTopKAndColloquialQueries() {
        var router = new IntentRouter(F.skills);
        assertThat(router.route("本月GMV合计最高的两个渠道是什么？列出渠道和金额。")).isEqualTo(Intent.QUERY);
        assertThat(IntentRouter.dataCue("这个月总共花了几个小时？")).isTrue();
        assertThat(IntentRouter.dataCue("How much was spent in total last week?")).isTrue();
        // 纯口径定义依然路由到 METADATA
        assertThat(router.route("GMV是什么")).isEqualTo(Intent.METADATA);
        assertThat(router.route("交易渠道日汇总有哪些列")).isEqualTo(Intent.METADATA);
    }

    @Test
    void rejectsSpuriousTimeGrainAndPreservesQuarterlyAndTrendGrains() {
        SemanticModel model = F.semantics.current();
        assertRejectedByVerifier(
                model,
                "本月按渠道统计GMV合计",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "dimensions": ["channel"],
                    "time": {"explicit": true, "range": "this_month", "grain": "month"}
                  }
                }
                """,
                "请省略 time.grain");
        var trendLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "dimensions": ["channel"],
                                    "time": {"explicit": true, "range": "this_month", "grain": "month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var trend = (ParseOutcome.Understood) trendLlm.parse("本月按月查看各渠道GMV趋势", model, alice);
        assertThat(trend.frame().grain()).isEqualTo("month");

        var quarterLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "time": {
                                      "explicit": true,
                                      "start": "2026-01-01",
                                      "end": "2026-12-31",
                                      "grain": "quarter"
                                    }
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var quarterly = (ParseOutcome.Understood) quarterLlm.parse("2026年按季度统计GMV", model, alice);
        assertThat(quarterly.source()).isEqualTo("model");
        assertThat(quarterly.frame().grain()).isEqualTo("quarter");
    }

    @Test
    void retainsInheritedTimeWhenFollowUpOmitsTimeObject() {
        var prev =
                ((ParseOutcome.Understood) rules.parse("本月按渠道汇总GMV", F.semantics.current(), alice))
                        .frame();
        var llm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "dimensions": ["channel"]
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var swapped =
                (ParseOutcome.Understood)
                        llm.parse(
                                "改看订单数合计，分组不变", F.semantics.current(), alice, new Turn(prev, null));
        assertThat(swapped.source()).isEqualTo("model");
        assertThat(swapped.frame().metrics()).containsExactly("order_cnt");
        assertThat(swapped.frame().range()).isEqualTo("this_month");
    }

    @Test
    void rejectsNonFirstMetricRankingReversedRatioAndMixedOrFilters() {
        SemanticModel model = F.semantics.current();
        assertRejectedByVerifier(
                model,
                "按订单数排前两名的渠道",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv", "order_cnt"],
                    "dimensions": ["channel"],
                    "order_by": [{"field": "order_cnt", "desc": true}],
                    "limit": 2
                  }
                }
                """,
                "metrics 首位");
        assertRejectedByVerifier(
                model,
                "各渠道订单数除以GMV",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv", "order_cnt"],
                    "dimensions": ["channel"],
                    "derived": [{"name": "metric_ratio", "expr": "ratio(order_cnt,gmv)"}]
                  }
                }
                """,
                "分子分母顺序");
        assertRejectedByVerifier(
                model,
                "直播或者华东或者单笔大于500的GMV",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "filter_logic": "OR",
                    "row_filters": [
                      {"field": "channel", "op": "eq", "value": "直播"},
                      {"field": "area", "op": "eq", "value": "华东"},
                      {"field": "gmv", "op": "gt", "value": 500}
                    ]
                  }
                }
                """,
                "OR 筛选");
        assertRejectedByVerifier(
                model,
                "按渠道看本月GMV环比从低到高排序",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "dimensions": ["channel"],
                    "time": {"explicit": true, "range": "this_month", "compare": "mom"},
                    "order_by": [{"field": "gmv_mom", "desc": false}]
                  }
                }
                """,
                "必须同时指定 limit");
        assertRejectedByVerifier(
                model,
                "按渠道汇总GMV和订单数并按订单数升序排列",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv", "order_cnt"],
                    "dimensions": ["channel"],
                    "order_by": [{"field": "order_cnt", "desc": false}]
                  }
                }
                """,
                "无上限排序");
        assertRejectedByVerifier(
                model,
                "按渠道看本月GMV环比增量",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "dimensions": ["channel"],
                    "time": {"explicit": true, "range": "this_month", "compare": "mom"},
                    "derived": [{"name": "gmv_delta", "expr": "delta(gmv)"}]
                  }
                }
                """,
                "delta 派生计算");
        assertRejectedByVerifier(
                model,
                "列出各渠道明细记录",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "dimensions": ["channel"],
                    "detail": true
                  }
                }
                """,
                "detail=true");
        assertRejectedByVerifier(
                model,
                "按GMV降序且渠道升序取前两名",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "dimensions": ["channel"],
                    "order_by": [
                      {"field": "gmv", "desc": true},
                      {"field": "channel", "desc": false}
                    ],
                    "limit": 2
                  }
                }
                """,
                "单个排序字段");
        assertRejectedByVerifier(
                model,
                "上月GMV是多少",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"]
                  }
                }
                """,
                "必须提供对应的 time 字段");
        assertRejectedByVerifier(
                model,
                "本月各渠道GMV与订单数比率并按GMV环比排前两名",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv", "order_cnt"],
                    "dimensions": ["channel"],
                    "time": {"explicit": true, "range": "this_month", "compare": "mom"},
                    "derived": [{"name": "metric_ratio", "expr": "ratio(gmv,order_cnt)"}],
                    "order_by": [{"field": "gmv_mom", "desc": true}],
                    "limit": 2
                  }
                }
                """,
                "排序字段 gmv_mom");
        assertRejectedByVerifier(
                model,
                "本月GMV是多少",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "time": {"explicit": true, "range": "last_month"}
                  }
                }
                """,
                "原问题指定的时间段冲突");
        assertRejectedByVerifier(
                model,
                "本月GMV是多少",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "time": {"explicit": true, "range": "this_month", "days": "workday"}
                  }
                }
                """,
                "未指定日历类型");
        assertRejectedByVerifier(
                model,
                "今年按月统计GMV",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "time": {"explicit": true, "range": "this_year", "grain": "year"}
                  }
                }
                """,
                "要求的粒度(month)不一致");
        assertRejectedByVerifier(
                model,
                "本月GMV月环比是多少",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "time": {"explicit": true, "range": "this_month", "compare": "wow"}
                  }
                }
                """,
                "对比方式(mom)不一致");
        assertRejectedByVerifier(
                model,
                "2026年1月1日至2026年1月15日的GMV是多少",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "time": {"explicit": true, "start": "2026-01-01", "end": "2026-12-31"}
                  }
                }
                """,
                "原问题指定的时间段冲突");
        // 追问对已有正向包含条件的维度追加排除条件时，必须保留原有包含集合
        var prevIn =
                new QuestionFrame(
                        List.of("gmv"),
                        List.of(),
                        java.util.Map.of("area", List.of("华东", "华北")),
                        java.util.Map.of(),
                        List.of(),
                        null,
                        "this_month",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        io.staffos.agent.nlq.Extra.NONE);
        var excludeFollowUp =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "row_filters": [{"field": "area", "op": "not_in", "value": ["华北"]}]
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var keptInclusion =
                (ParseOutcome.Understood)
                        excludeFollowUp.parse(
                                "如果不算华北那一块，还剩多少GMV", model, alice, new Turn(prevIn, null));
        assertThat(keptInclusion.source()).isEqualTo("model");
        assertThat(keptInclusion.frame().filters().get("area")).containsExactly("华东", "华北");
        assertThat(keptInclusion.frame().excluded().get("area")).containsExactly("华北");

        // 派生比率门槛按百分比归一为小数（10% -> 0.1）
        var ratioHavingLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt", "gmv"],
                                    "dimensions": ["channel"],
                                    "derived": [{"name": "metric_ratio", "expr": "ratio(order_cnt,gmv)"}],
                                    "having": [{"field": "metric_ratio", "op": "gt", "value": 10, "unit": "%"}]
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var ratioHaving =
                (ParseOutcome.Understood) ratioHavingLlm.parse("各渠道订单数与GMV比率大于10%", model, alice);
        assertThat(ratioHaving.source()).isEqualTo("model");
        assertThat(ratioHaving.frame().thresholds().getFirst().value())
                .isEqualByComparingTo(new BigDecimal("0.1"));
        // 部分追问 time 对象仅提供 range 时分别保留前轮 compare、grain 与 days
        var prevCompare =
                new QuestionFrame(
                        List.of("gmv"),
                        List.of("channel"),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        List.of(),
                        null,
                        "this_month",
                        null,
                        null,
                        "mom",
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        io.staffos.agent.nlq.Extra.NONE);
        var partialTimeLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "dimensions": ["channel"],
                                    "time": {"explicit": true, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var keptCompare =
                (ParseOutcome.Understood)
                        partialTimeLlm.parse(
                                "改看订单数合计，分组不变", model, alice, new Turn(prevCompare, null));
        assertThat(keptCompare.source()).isEqualTo("model");
        assertThat(keptCompare.frame().compare()).isEqualTo("mom");

        var prevGrain =
                new QuestionFrame(
                        List.of("gmv"),
                        List.of(),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        List.of(),
                        null,
                        "this_month",
                        null,
                        "day",
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        io.staffos.agent.nlq.Extra.NONE);
        var partialGrainLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "time": {"explicit": true, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var keptGrain =
                (ParseOutcome.Understood)
                        partialGrainLlm.parse(
                                "改看订单数合计，分组不变", model, alice, new Turn(prevGrain, null));
        assertThat(keptGrain.source()).isEqualTo("model");
        assertThat(keptGrain.frame().grain()).isEqualTo("day");

        var prevDays =
                new QuestionFrame(
                        List.of("gmv"),
                        List.of("channel"),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        List.of(),
                        null,
                        "this_month",
                        null,
                        null,
                        "mom",
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        new io.staffos.agent.nlq.Extra(
                                false, List.of(), null, null, "workday", null));
        var holidayFixture = new AgentFixture(null, AgentFixture.holidays(2025, 2026));
        var holidayLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "dimensions": ["channel"],
                                    "time": {"explicit": true, "range": "this_month"}
                                  }
                                }
                                """,
                        holidayFixture.queries,
                        rules);
        var keptDays =
                (ParseOutcome.Understood)
                        holidayLlm.parse(
                                "改看订单数合计，分组不变",
                                holidayFixture.semantics.current(),
                                alice,
                                new Turn(prevDays, null));
        assertThat(keptDays.source()).isEqualTo("model");
        assertThat(keptDays.frame().compare()).isEqualTo("mom");
        assertThat(keptDays.frame().extra().days()).isEqualTo("workday");
    }

    @Test
    void convertsRowFilterUnitsIndependentlyOfOutputMetricsAndExposesCompositeMetrics() {
        SemanticModel base = F.semantics.current();
        // 1. 输出指标仅选 order_cnt，逐行筛选 gmv > 1 万元，仍须按数据集已发布字段单位（元）换算为 10000
        AtomicReference<String> unitErr = new AtomicReference<>();
        var unitLlm =
                new LlmQuestionParser(
                        (s, u) -> {
                            unitErr.set(u);
                            return """
                            {
                              "status": "EXECUTABLE",
                              "intent": {
                                "dataset": "ds_trade",
                                "metrics": ["order_cnt"],
                                "row_filters": [{"field": "gmv", "op": "gt", "value": 1, "unit": "万元"}]
                              }
                            }
                            """;
                        },
                        F.queries,
                        rules);
        var rawCounted = unitLlm.parse("单笔GMV大于1万元的订单数", base, alice);
        assertThat(rawCounted)
                .as("repair=%s", unitErr.get())
                .isInstanceOf(ParseOutcome.Understood.class);
        var counted = (ParseOutcome.Understood) rawCounted;
        assertThat(counted.source()).isEqualTo("model");
        assertThat(counted.frame().extra().rows()).hasSize(1);
        assertThat(counted.frame().extra().rows().getFirst().value())
                .isEqualByComparingTo(new BigDecimal("10000"));

        // 2. 已发布复合指标（caliber.dataset 为空）须出现在授权目录提示词中
        Metric aov =
                new Metric(
                        "aov",
                        "客单价",
                        List.of("笔单价"),
                        "交易额除以订单数",
                        "trade",
                        MetricType.COMPOSITE,
                        "元",
                        "currency",
                        Polarity.HIGHER_BETTER,
                        "aov@v1",
                        "alice",
                        List.of("gmv", "order_cnt"),
                        null);
        MetricCaliber aovCaliber =
                new MetricCaliber(
                        "aov@v1",
                        "aov",
                        1,
                        "",
                        null,
                        null,
                        null,
                        List.of(),
                        "",
                        Additivity.NON_ADDITIVE,
                        "全渠道",
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        "admin",
                        "gmv / order_cnt",
                        null);
        SemanticModel withComposite =
                base.toBuilder().putMetric(aov).putCaliber(aovCaliber).build();
        AtomicReference<String> prompt = new AtomicReference<>();
        new LlmQuestionParser(
                        (s, u) -> {
                            prompt.set(s);
                            return "{\"status\":\"CLARIFY\",\"reason\":\"OTHER\",\"clarification\":\"ok\"}";
                        },
                        F.queries,
                        rules)
                .parse("本月客单价是多少", withComposite, alice);
        assertThat(prompt.get()).contains("aov：客单价");
    }

    @Test
    void preservesUnchangedFollowUpFiltersAndIntersectsRepeatedAndFilters() {
        SemanticModel model = F.semantics.current();
        var prev =
                ((ParseOutcome.Understood) rules.parse("本月华东按渠道汇总GMV和订单数", model, alice)).frame();
        var followUpLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "dimensions": ["channel"]
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var kept =
                (ParseOutcome.Understood)
                        followUpLlm.parse("看后一个，其他条件不变", model, alice, new Turn(prev, null));
        assertThat(kept.source()).isEqualTo("model");
        assertThat(kept.frame().metrics()).containsExactly("order_cnt");
        assertThat(kept.frame().filters().get("area")).containsExactly("华东");
        assertThat(kept.frame().range()).isEqualTo("this_month");

        // 继承上一轮 OR 组合条件并叠加独立数值条件，保留 either=true
        var prevOr =
                new QuestionFrame(
                        List.of("gmv"),
                        List.of(),
                        java.util.Map.of("area", List.of("华东"), "channel", List.of("直播")),
                        java.util.Map.of(),
                        List.of(),
                        null,
                        "this_month",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        new io.staffos.agent.nlq.Extra(
                                true,
                                List.of(
                                        new io.staffos.agent.nlq.Extra.RowLimit(
                                                "pay_amount",
                                                "支付金额",
                                                "",
                                                "gt",
                                                new BigDecimal("500"),
                                                "CNY")),
                                null,
                                null,
                                null,
                                null));
        var addNumericLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "row_filters": [{"field": "order_cnt", "op": "gt", "value": 2}]
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var mergedOr =
                (ParseOutcome.Understood)
                        addNumericLlm.parse("再加上订单数大于2的条件", model, alice, new Turn(prevOr, null));
        assertThat(mergedOr.source()).isEqualTo("model");
        assertThat(mergedOr.frame().extra().either()).isTrue();
        assertThat(mergedOr.frame().filters()).containsKeys("area", "channel");
        assertThat(mergedOr.frame().extra().rows())
                .extracting(io.staffos.agent.nlq.Extra.RowLimit::field)
                .containsExactlyInAnyOrder("pay_amount", "order_cnt");

        var intersectLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "filter_logic": "AND",
                                    "row_filters": [
                                      {"field": "channel", "op": "in", "value": ["直播", "搜索"]},
                                      {"field": "channel", "op": "in", "value": ["直播", "线下"]}
                                    ]
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var intersected =
                (ParseOutcome.Understood) intersectLlm.parse("直播和搜索且直播和线下的GMV", model, alice);
        assertThat(intersected.source()).isEqualTo("model");
        assertThat(intersected.frame().filters().get("channel")).containsExactly("直播");

        assertRejectedByVerifier(
                model,
                "同时是直播和搜索的GMV",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "filter_logic": "AND",
                    "row_filters": [
                      {"field": "channel", "op": "eq", "value": "直播"},
                      {"field": "channel", "op": "eq", "value": "搜索"}
                    ]
                  }
                }
                """,
                "没有交集");

        // 明确要求同比但省略 time.compare 时必须被校验拦截触发修复
        assertRejectedByVerifier(
                model,
                "本月GMV同比是多少",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "time": {"explicit": true, "range": "this_month"}
                  }
                }
                """,
                "请提供 time.compare");
        assertRejectedByVerifier(
                model,
                "GMV同比是多少",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"]
                  }
                }
                """,
                "请提供 time.compare");

        // 结构化追问未修改汇总门槛时自动继承适用的前轮 having 条件
        var prevHaving =
                new QuestionFrame(
                        List.of("gmv", "order_cnt"),
                        List.of("channel"),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        List.of(
                                new io.staffos.agent.nlq.Threshold(
                                        "order_cnt", "gt", BigDecimal.valueOf(100))),
                        null,
                        "this_month",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        io.staffos.agent.nlq.Extra.NONE);
        var keepHavingLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "dimensions": ["channel"],
                                    "time": {"explicit": false, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var keptHaving =
                (ParseOutcome.Understood)
                        keepHavingLlm.parse(
                                "看后一个，其他条件不变", model, alice, new Turn(prevHaving, null));
        assertThat(keptHaving.source()).isEqualTo("model");
        assertThat(keptHaving.frame().metrics()).containsExactly("order_cnt");
        assertThat(keptHaving.frame().thresholds())
                .containsExactly(
                        new io.staffos.agent.nlq.Threshold(
                                "order_cnt", "gt", BigDecimal.valueOf(100)));

        // 追问显式去掉门槛时不再继承前轮 having
        var droppedHaving =
                (ParseOutcome.Understood)
                        keepHavingLlm.parse(
                                "去掉刚才那个门槛，只看后一个", model, alice, new Turn(prevHaving, null));
        assertThat(droppedHaving.source()).isEqualTo("model");
        assertThat(droppedHaving.frame().thresholds()).isEmpty();

        // 结构化追问省略 order_by/limit 时保留前轮排名条件；显式看全部或去掉排名时取消
        var prevRanked =
                new QuestionFrame(
                        List.of("gmv", "order_cnt"),
                        List.of("channel"),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        List.of(),
                        null,
                        "this_month",
                        null,
                        null,
                        null,
                        null,
                        2,
                        false,
                        null,
                        List.of(),
                        io.staffos.agent.nlq.Extra.NONE);
        var keepRankLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "dimensions": ["channel"],
                                    "time": {"explicit": false, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var keptRank =
                (ParseOutcome.Understood)
                        keepRankLlm.parse("看前者，其他条件不变", model, alice, new Turn(prevRanked, null));
        assertThat(keptRank.source()).isEqualTo("model");
        assertThat(keptRank.frame().metrics()).containsExactly("gmv");
        assertThat(keptRank.frame().top()).isEqualTo(2);
        assertThat(keptRank.frame().ascending()).isFalse();

        var droppedRank =
                (ParseOutcome.Understood)
                        keepRankLlm.parse("看前者，去掉刚才那个约束", model, alice, new Turn(prevRanked, null));
        assertThat(droppedRank.source()).isEqualTo("model");
        assertThat(droppedRank.frame().top()).isNull();

        // 节假日同比问数在结构化路径中必须保留识别出的去年同节日区间（而非简单日历减一年）
        var holidayFixture = new AgentFixture(null, AgentFixture.holidays(2025, 2026));
        var holidayRules = new RuleBasedQuestionParser(holidayFixture.queries);
        var holidayLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "time": {
                                      "explicit": true,
                                      "start": "2026-10-01",
                                      "end": "2026-10-07",
                                      "compare": "yoy"
                                    }
                                  }
                                }
                                """,
                        holidayFixture.queries,
                        holidayRules);
        var holidayOut =
                (ParseOutcome.Understood)
                        holidayLlm.parse(
                                "国庆期间GMV同比是多少",
                                holidayFixture.semantics.current(),
                                DemoModel.steward("sam"));
        assertThat(holidayOut.source()).isEqualTo("model");
        assertThat(holidayOut.query().time().range().lastYear())
                .isEqualTo(
                        new io.staffos.query.protocol.TimeSpec.Span(
                                java.time.LocalDate.of(2025, 10, 1),
                                java.time.LocalDate.of(2025, 10, 8)));

        // 追问显式切换日历类型（工作日 -> 休息日）时，模型重复旧值 days=workday 必须被拦截修复
        var prevWorkday =
                new QuestionFrame(
                        List.of("gmv", "order_cnt"),
                        List.of(),
                        java.util.Map.of("channel", List.of("直播")),
                        java.util.Map.of(),
                        List.of(),
                        null,
                        "this_month",
                        null,
                        "month",
                        "yoy",
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        new io.staffos.agent.nlq.Extra(
                                false, List.of(), null, null, "workday", null, null));
        AtomicInteger calendarCalls = new AtomicInteger();
        AtomicReference<String> calendarRepair = new AtomicReference<>();
        var staleCalendarLlm =
                new LlmQuestionParser(
                        (s, u) -> {
                            if (calendarCalls.incrementAndGet() == 2) {
                                calendarRepair.set(u);
                            }
                            return """
                            {
                              "status": "EXECUTABLE",
                              "follow_up": true,
                              "intent": {
                                "dataset": "ds_trade",
                                "metrics": ["order_cnt"],
                                "time": {
                                  "explicit": false,
                                  "range": "this_month",
                                  "grain": "month",
                                  "compare": "yoy",
                                  "days": "workday"
                                }
                              }
                            }
                            """;
                        },
                        holidayFixture.queries,
                        holidayRules);
        staleCalendarLlm.parse(
                "看后一个，改看休息日",
                holidayFixture.semantics.current(),
                DemoModel.steward("sam"),
                new Turn(prevWorkday, null));
        assertThat(calendarCalls.get()).isEqualTo(2);
        assertThat(calendarRepair.get()).contains("日历口径(offday)不一致");

        // 追问移除非时间条件（渠道筛选）时，必须继续保留前轮的 grain、compare 与 days
        var dropChannelLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "time": {"explicit": false, "range": "this_month"}
                                  }
                                }
                                """,
                        holidayFixture.queries,
                        holidayRules);
        var keptTimeOnFilterDrop =
                (ParseOutcome.Understood)
                        dropChannelLlm.parse(
                                "看后一个，去掉刚才那个范围筛选",
                                holidayFixture.semantics.current(),
                                DemoModel.steward("sam"),
                                new Turn(prevWorkday, null));
        assertThat(keptTimeOnFilterDrop.source()).isEqualTo("model");
        assertThat(keptTimeOnFilterDrop.frame().grain()).isEqualTo("month");
        assertThat(keptTimeOnFilterDrop.frame().compare()).isEqualTo("yoy");
        assertThat(keptTimeOnFilterDrop.frame().extra().days()).isEqualTo("workday");

        // 追问新增 OR 条件时必须保留上一轮的单条记录数值条件与排除条件
        var prevRowLimit =
                new QuestionFrame(
                        List.of("gmv", "order_cnt"),
                        List.of(),
                        java.util.Map.of(),
                        java.util.Map.of("area", List.of("华北")),
                        List.of(),
                        null,
                        "this_month",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        new io.staffos.agent.nlq.Extra(
                                false,
                                List.of(
                                        new io.staffos.agent.nlq.Extra.RowLimit(
                                                "pay_amount",
                                                "GMV",
                                                "元",
                                                "gt",
                                                BigDecimal.valueOf(500),
                                                "")),
                                null,
                                null,
                                null,
                                null,
                                null));
        var addOrLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["gmv"],
                                    "filter_logic": "OR",
                                    "row_filters": [
                                      {"field": "area", "op": "eq", "value": "华东"},
                                      {"field": "channel", "op": "eq", "value": "直播"}
                                    ],
                                    "time": {"explicit": false, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var keptRowOnOr =
                (ParseOutcome.Understood)
                        addOrLlm.parse("看前者，加上华东或者直播", model, alice, new Turn(prevRowLimit, null));
        assertThat(keptRowOnOr.source()).isEqualTo("model");
        assertThat(keptRowOnOr.frame().extra().either()).isTrue();
        assertThat(keptRowOnOr.frame().filters()).containsKeys("area", "channel");
        assertThat(keptRowOnOr.frame().excluded().get("area")).containsExactly("华北");
        assertThat(keptRowOnOr.frame().extra().rows())
                .extracting(io.staffos.agent.nlq.Extra.RowLimit::field)
                .containsExactly("pay_amount");

        // 会话存在前轮但模型判定为独立新问题（follow_up=false）且原问未提时间时，不得编造 time.range
        AtomicInteger newQCalls = new AtomicInteger();
        AtomicReference<String> newQRepair = new AtomicReference<>();
        var newQHallucinatedTimeLlm =
                new LlmQuestionParser(
                        (s, u) -> {
                            if (newQCalls.incrementAndGet() == 2) {
                                newQRepair.set(u);
                            }
                            return """
                            {
                              "status": "EXECUTABLE",
                              "follow_up": false,
                              "intent": {
                                "dataset": "ds_trade",
                                "metrics": ["order_cnt"],
                                "time": {"explicit": true, "range": "last_month"}
                              }
                            }
                            """;
                        },
                        F.queries,
                        rules);
        newQHallucinatedTimeLlm.parse("顺便问下后一个整体表现怎么样", model, alice, new Turn(prevRowLimit, null));
        assertThat(newQCalls.get()).isEqualTo(2);
        assertThat(newQRepair.get()).contains("不得自行补充 time.range");

        // 追问省略 dimensions 且未取消分组时保留前轮维度；去掉门槛时不得误删前轮行级筛选与单笔数值条件
        var prevGroupedWithFilters =
                new QuestionFrame(
                        List.of("gmv", "order_cnt"),
                        List.of("channel"),
                        java.util.Map.of("area", List.of("华东")),
                        java.util.Map.of(),
                        List.of(
                                new io.staffos.agent.nlq.Threshold(
                                        "order_cnt", "gt", BigDecimal.valueOf(100))),
                        null,
                        "this_month",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        new io.staffos.agent.nlq.Extra(
                                false,
                                List.of(
                                        new io.staffos.agent.nlq.Extra.RowLimit(
                                                "pay_amount",
                                                "GMV",
                                                "元",
                                                "gt",
                                                BigDecimal.valueOf(500),
                                                "")),
                                null,
                                null,
                                null,
                                null,
                                null));
        var omitDimsLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "time": {"explicit": false, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var keptDimsAndFilters =
                (ParseOutcome.Understood)
                        omitDimsLlm.parse(
                                "看后一个，去掉刚才那个门槛，其他条件不变",
                                model,
                                alice,
                                new Turn(prevGroupedWithFilters, null));
        assertThat(keptDimsAndFilters.source()).isEqualTo("model");
        assertThat(keptDimsAndFilters.frame().dimensions()).containsExactly("channel");
        assertThat(keptDimsAndFilters.frame().filters().get("area")).containsExactly("华东");
        assertThat(keptDimsAndFilters.frame().extra().rows())
                .extracting(io.staffos.agent.nlq.Extra.RowLimit::field)
                .containsExactly("pay_amount");
        assertThat(keptDimsAndFilters.frame().thresholds()).isEmpty();

        // 追问为已有下限的单条记录字段追加上限时，必须保留原有下限形成互补区间
        var addUpperBoundLlm =
                new LlmQuestionParser(
                        (s, u) ->
                                """
                                {
                                  "status": "EXECUTABLE",
                                  "follow_up": true,
                                  "intent": {
                                    "dataset": "ds_trade",
                                    "metrics": ["order_cnt"],
                                    "dimensions": ["channel"],
                                    "row_filters": [
                                      {"field": "pay_amount", "op": "lt", "value": 1000, "unit": "元"}
                                    ],
                                    "time": {"explicit": false, "range": "this_month"}
                                  }
                                }
                                """,
                        F.queries,
                        rules);
        var complementaryBounds =
                (ParseOutcome.Understood)
                        addUpperBoundLlm.parse(
                                "看后一个，再加上单笔不超过1000元",
                                model,
                                alice,
                                new Turn(prevGroupedWithFilters, null));
        assertThat(complementaryBounds.source()).isEqualTo("model");
        assertThat(complementaryBounds.frame().extra().rows())
                .extracting(io.staffos.agent.nlq.Extra.RowLimit::op)
                .containsExactlyInAnyOrder("lt", "gt");

        // 行级筛选引用其他数据集的同名底表字段指标时，不得跨数据集误绑定到目标数据集
        var tradeDs = model.dataset("ds_trade").orElseThrow();
        var gmvCaliber =
                model.caliber(model.metric("gmv").orElseThrow().defaultCaliber()).orElseThrow();
        var foreignDs =
                new Dataset(
                        "ds_refund_dup",
                        "售后表",
                        tradeDs.domain(),
                        tradeDs.type(),
                        tradeDs.grain(),
                        tradeDs.dataSource(),
                        tradeDs.baseTable(),
                        tradeDs.baseAlias(),
                        tradeDs.joins(),
                        tradeDs.timeField(),
                        tradeDs.freshnessSla(),
                        tradeDs.fields(),
                        tradeDs.baseSql(),
                        null);
        var foreignMetric =
                new Metric(
                        "foreign_refund_amt",
                        "外部退款额",
                        List.of(),
                        "外部表退款额",
                        tradeDs.domain(),
                        MetricType.ATOMIC,
                        "元",
                        "currency",
                        Polarity.HIGHER_BETTER,
                        "foreign_refund_amt@v1",
                        "alice",
                        List.of(),
                        null);
        var foreignCaliber =
                new MetricCaliber(
                        "foreign_refund_amt@v1",
                        "foreign_refund_amt",
                        1,
                        "ds_refund_dup",
                        gmvCaliber.aggregation(),
                        null,
                        null,
                        List.of(),
                        "",
                        Additivity.ADDITIVE,
                        "全渠道",
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        "admin",
                        null,
                        null);
        var modelWithForeign =
                model.toBuilder()
                        .putDataset(foreignDs)
                        .putMetric(foreignMetric)
                        .putCaliber(foreignCaliber)
                        .build();
        assertRejectedByVerifier(
                modelWithForeign,
                "外部退款额大于100的GMV",
                """
                {
                  "status": "EXECUTABLE",
                  "intent": {
                    "dataset": "ds_trade",
                    "metrics": ["gmv"],
                    "row_filters": [{"field": "foreign_refund_amt", "op": "gt", "value": 100}]
                  }
                }
                """,
                "未找到授权字段: foreign_refund_amt");
    }

    private void assertRejectedByVerifier(
            SemanticModel model, String question, String badIntentJson, String expectedError) {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> repairPrompt = new AtomicReference<>();
        var llm =
                new LlmQuestionParser(
                        (system, user) -> {
                            if (calls.incrementAndGet() == 2) {
                                repairPrompt.set(user);
                            }
                            return badIntentJson;
                        },
                        F.queries,
                        rules);
        var outcome = llm.parse(question, model, alice);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(repairPrompt.get()).contains(expectedError);
        if (outcome instanceof ParseOutcome.Understood u) {
            assertThat(u.source()).isNotEqualTo("model");
        }
    }
}

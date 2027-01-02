package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.ObservationRegistry;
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
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class IntentDerivationTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 15);
    private static final Scope USER = DemoModel.steward("sam");
    private static final InMemorySemanticRepository MODEL =
            new InMemorySemanticRepository(DemoModel.load(DATE));
    private static final QueryService QUERIES = service();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static QueryService service() {
        return service(MODEL);
    }

    private static QueryService service(InMemorySemanticRepository repository) {
        var ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:intent"
                        + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(ds, DATE);
        var clock = Clock.fixed(DATE.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        return new QueryService(
                repository,
                new SemanticCompiler(
                        new PermissionEngine(), new TimeResolver(clock, ZoneOffset.UTC, 1)),
                new JdbcQueryExecutor(Map.of("warehouse", ds)),
                new ResultCache(clock, Duration.ofMinutes(1), 10),
                new ResultStore(10),
                QueryLimits.DEFAULTS,
                ObservationRegistry.NOOP);
    }

    private static ParseOutcome.Understood verify(
            String text, String metrics, String expr, String time, Turn turn) {
        return grouped(text, metrics, expr, time, turn, "\"channel\"");
    }

    private static ParseOutcome.Understood grouped(
            String text, String metrics, String expr, String time, Turn turn, String dims) {
        String extra =
                expr.isEmpty()
                        ? ""
                        : ",\"derived\":[{\"name\":\"value\",\"expr\":\"" + expr + "\"}]";
        String response =
                """
                {"status":"EXECUTABLE","follow_up":%s,"intent":{"dataset":"ds_trade",
                 "metrics":[%s],"dimensions":[%s]%s%s}}
                """
                        .formatted(turn.previous() != null, metrics, dims, extra, time);
        var intent = SemanticIntent.parse(JSON.readTree(response)).orElseThrow();
        var result =
                SemanticIntentVerifier.verify(
                        text, intent, MODEL.current(USER), USER, turn, QUERIES);
        assertThat(result).isInstanceOf(ParseOutcome.Understood.class);
        var answer = (ParseOutcome.Understood) result;
        assertThat(answer.frame().replays(answer.query())).isTrue();
        return answer;
    }

    @Test
    void keepsRequestedGroupsAndTheNamedRankingMetric() {
        String month = ",\"time\":{\"range\":\"this_month\"}";
        String text = "本月各渠道GMV";
        for (var group : java.util.List.of("", "\"area\"", "\"channel\",\"area\"")) {
            assertThatThrownBy(() -> grouped(text, "\"gmv\"", "", month, Turn.NEW, group))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        var ranked = text + "和订单数，按GMV取前2名";
        String order = month + ",\"order_by\":[{\"field\":\"gmv\",\"desc\":true}],\"limit\":2";
        assertThatThrownBy(() ->
                        verify(
                                ranked,
                                "\"order_cnt\",\"gmv\"",
                                "",
                                order.replace("gmv", "order_cnt"),
                                Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThat(verify(ranked, "\"gmv\",\"order_cnt\"", "", order, Turn.NEW).frame().top())
                .isEqualTo(2);
    }

    @Test
    void cannotInventGroupingOrDiscardArithmetic() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        assertThatThrownBy(() -> verify("本月GMV", "\"gmv\"", "", month, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        var total = grouped("本月GMV", "\"gmv\"", "", month, Turn.NEW, "");
        assertThat(total.query().dimensions()).isEmpty();
        for (var op : java.util.List.of("减去", "乘以", "加上")) {
            assertThatThrownBy(() ->
                            verify(
                                    "本月各渠道GMV" + op + "退款金额",
                                    "\"gmv\",\"refund_amount\"",
                                    "",
                                    month,
                                    Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        var grouped = verify("本月各渠道GMV", "\"gmv\"", "", month, Turn.NEW);
        assertThat(
                        verify("保持原条件", "\"gmv\"", "", "", new Turn(grouped.frame(), null))
                                .frame()
                                .dimensions())
                .containsExactly("channel");
    }

    @Test
    void ratiosCannotAuthorizeUnrepresentedArithmetic() {
        var time = ",\"time\":{\"range\":\"this_month\"}";
        var text = "本月各渠道GMV/订单数";
        var metrics = "\"gmv\",\"order_cnt\"";
        var expr = "ratio(gmv,order_cnt)";
        assertThat(verify(text, metrics, expr, time, Turn.NEW).frame().calc()).isEqualTo("ratio");
        for (String more : java.util.List.of("×2", "*2", "/2", "+2", "-2")) {
            assertThatThrownBy(() -> verify(text + more, metrics, expr, time, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
            assertThatThrownBy(() -> verify("本月各渠道GMV与订单数比率" + more, metrics, expr, time, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
    }

    @Test
    void rankingAMeasureBeforeDivisionCannotBecomeRankingTheQuotient() {
        String month =
                ",\"time\":{\"range\":\"this_month\"},\"order_by\":[{\"field\":\"metric_ratio\",\"desc\":true}],\"limit\":2";
        String metrics = "\"gmv\",\"order_cnt\"";
        String calc = "ratio(gmv,order_cnt)";
        for (String question :
                java.util.List.of("本月各渠道按GMV取前2名，再算GMV除以订单数", "本月各渠道按订单数取前2名，再算GMV除以订单数")) {
            assertThatThrownBy(() -> verify(question, metrics, calc, month, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        var result = verify("本月各渠道按GMV除以订单数取前2名", metrics, calc, month, Turn.NEW);
        assertThat(result.frame().top()).isEqualTo(2);
        assertThat(result.frame().calc()).isEqualTo(QuestionFrame.RATIO);
    }

    @Test
    void sharesMustRetainTheRequestedDenominator() {
        String query = "本月按渠道分组看GMV占全部渠道的比例，仅看直播";
        String body =
                ",\"time\":{\"range\":\"this_month\"},\"row_filters\":[{\"field\":\"channel\",\"op\":\"eq\",\"value\":\"直播\"}]";
        assertThatThrownBy(() -> single(query, "share(gmv)", Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(query, "\"gmv\"", "share(gmv)", body, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void streakCannotScanForMatchesOutsideTheLatestCompletePeriods() {
        assertThatThrownBy(() ->
                        verify(
                                "本月各渠道GMV连续2天下降",
                                "\"gmv\"",
                                "falls(gmv,2)",
                                ",\"time\":{\"range\":\"this_month\"}",
                                Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        var result =
                verify(
                        "2026年12月12日至2026年12月14日各渠道GMV连续2天下降",
                        "\"gmv\"",
                        "falls(gmv,2)",
                        ",\"time\":{\"start\":\"2026-12-12\",\"end\":\"2026-12-14\"}",
                        Turn.NEW);
        assertThat(result.frame().dates())
                .isEqualTo(new Dates(DATE.minusDays(3), DATE.minusDays(1)));
    }

    @Test
    void unsupportedAggregateCannotBecomeTheRawMetric() {
        String time = ",\"time\":{\"range\":\"this_month\"}";
        for (var op : java.util.List.of("中位数", "平均值", "均值", "月均", "贡献度")) {
            assertThatThrownBy(() -> verify("本月各渠道GMV" + op, "\"gmv\"", "", time, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        assertThat(verify("本月各渠道GMV合计", "\"gmv\"", "", time, Turn.NEW).frame().calc()).isNull();
    }

    @Test
    void unresolvedScopeCannotDisappearFromTheRequestedMetric() {
        var time = ",\"time\":{\"range\":\"this_month\"}";
        for (var condition : java.util.List.of("新客", "首次到访的客户", "首次付款者", "自营网点", "未上架")) {
            assertThatThrownBy(() ->
                            verify("本月各渠道" + condition + "的GMV", "\"gmv\"", "", time, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        assertThat(verify("本月各渠道GMV", "\"gmv\"", "", time, Turn.NEW).frame().metrics())
                .containsExactly("gmv");
    }

    @Test
    void followUpKeepsTheRequestedMeasuresUnlessExplicitlyChanged() {
        String month = ",\"time\":{\"range\":\"this_month\"}";
        var turn = new Turn(verify("本月各渠道GMV", "\"gmv\"", "", month, Turn.NEW).frame(), null);
        String both = "\"gmv\",\"order_cnt\"";
        String count = "\"order_cnt\"";
        for (String metrics : java.util.List.of(count, both)) {
            assertThatThrownBy(() -> verify("保持原条件", metrics, "", "", turn))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        assertThat(verify("保持原条件", "\"gmv\"", "", "", turn).frame().metrics())
                .containsExactly("gmv");
        assertThatThrownBy(() -> verify("改看订单数", both, "", "", turn))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThat(verify("改看订单数", count, "", "", turn).frame().metrics())
                .containsExactly("order_cnt");
        assertThatThrownBy(() -> verify("同时看订单数", count, "", "", turn))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThat(verify("同时看订单数", both, "", "", turn).frame().metrics())
                .containsExactly("gmv", "order_cnt");
    }

    @Test
    void metricReferencesFollowThePreviousOrder() {
        var first =
                verify(
                        "本月各渠道GMV和订单数",
                        "\"gmv\",\"order_cnt\"",
                        "",
                        ",\"time\":{\"range\":\"this_month\"}",
                        Turn.NEW);
        var turn = new Turn(first.frame(), null);
        assertThat(verify("看后者", "\"order_cnt\"", "", "", turn).frame().metrics())
                .containsExactly("order_cnt");
        for (var question : java.util.List.of("看后一个", "看前者和看后者", "保持原条件")) {
            assertThatThrownBy(() -> verify(question, "\"gmv\"", "", "", turn))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
    }

    @Test
    void comparisonDirectionCannotLoseItsImplicitThreshold() {
        String time = ",\"time\":{\"range\":\"this_month\",\"compare\":\"mom\"}";
        String query = "本月各渠道GMV环比";
        for (String condition : java.util.List.of("为负", "为正", "负增长", "正增长")) {
            assertThatThrownBy(() -> verify(query + condition, "\"gmv\"", "", time, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        assertThat(verify(query, "\"gmv\"", "", time, Turn.NEW).frame().thresholds()).isEmpty();
        String bound = ",\"having\":[{\"field\":\"gmv_mom\",\"op\":\"lt\",\"value\":0}]";
        String negative = query + "为负";
        var result = verify(negative, "\"gmv\"", "", time + bound, Turn.NEW);
        assertThat(result.query().having()).isNotNull();
        assertThat(result.frame().thresholds())
                .containsExactly(
                        new Threshold("gmv", "lt", java.math.BigDecimal.ZERO, Threshold.CHANGE));
        QUERIES.execute(result.query(), USER);
        for (var wrong :
                java.util.List.of(
                        bound.replace("lt", "gt"),
                        bound.replace("0", "1"),
                        bound.replace("mom", "yoy"),
                        bound.replace("gmv_mom", "gmv"))) {
            assertThatThrownBy(() -> verify(negative, "\"gmv\"", "", time + wrong, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        assertThatThrownBy(() -> verify(query, "\"gmv\"", "", time + bound, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void foreignScopeMustBeUnderstoodBeforeExecution() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        for (String restriction :
                java.util.List.of(
                        "for new customers",
                        "for wholesale partners",
                        "with membership tier gold")) {
            assertThatThrownBy(() ->
                            verify(
                                    "GMV " + restriction + " this month by channel",
                                    "\"gmv\"",
                                    "",
                                    month,
                                    Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        assertThat(
                        verify(
                                        "What was the total GMV by channel this month?",
                                        "\"gmv\"",
                                        "",
                                        month,
                                        Turn.NEW)
                                .frame()
                                .dimensions())
                .containsExactly("channel");
    }

    @Test
    void excludingOneNamedGroupKeepsTheOtherGroups() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        var original =
                grouped("本月按大区和渠道汇总GMV", "\"gmv\"", "", month, Turn.NEW, "\"area\",\"channel\"");
        var turn = new Turn(original.frame(), null);
        var result = grouped("不按渠道", "\"gmv\"", "", "", turn, "\"area\"");
        assertThat(result.frame().dimensions()).containsExactly("area");
        assertThat(grouped("不按渠道", "\"gmv\"", "", "", turn, "").frame().dimensions())
                .containsExactly("area");
        assertThatThrownBy(() -> grouped("不按渠道", "\"gmv\"", "", "", turn, "\"area\",\"channel\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void additiveGroupingKeepsTheEarlierDimensionAndReplacementDoesNot() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        var first = verify("本月各渠道GMV", "\"gmv\"", "", month, Turn.NEW);
        var turn = new Turn(first.frame(), null);
        String both = "\"channel\",\"area\"";
        for (String edit : java.util.List.of("再按大区", "同时按大区")) {
            assertThat(grouped(edit, "\"gmv\"", "", "", turn, both).frame().dimensions())
                    .containsExactly("channel", "area");
            for (var dropped : java.util.List.of("\"area\"", "\"channel\"")) {
                assertThatThrownBy(() -> grouped(edit, "\"gmv\"", "", "", turn, dropped))
                        .isInstanceOf(IntentBindings.VerificationException.class);
            }
        }
        assertThat(grouped("改按大区", "\"gmv\"", "", "", turn, "\"area\"").frame().dimensions())
                .containsExactly("area");
    }

    @Test
    void explicitChangeThresholdIsComparedOnTheDerivedColumn() {
        var time = ",\"time\":{\"range\":\"this_month\",\"compare\":\"mom\"}";
        var growth = "本月各渠道GMV环比增长超过10%";
        var bound = ",\"having\":[{\"field\":\"gmv_mom\",\"op\":\"gt\",\"value\":0.1}]";
        var answer = verify(growth, "\"gmv\"", "", time + bound, Turn.NEW);
        assertThat(answer.frame().thresholds())
                .containsExactly(
                        new Threshold(
                                "gmv", "gt", new java.math.BigDecimal("0.1"), Threshold.CHANGE));
        QUERIES.execute(answer.query(), USER);
        for (var wrong :
                java.util.List.of(
                        "",
                        bound.replace("0.1", "0.01"),
                        bound.replace("gt", "lte"),
                        bound.replace("gmv_mom", "gmv"))) {
            assertThatThrownBy(() -> verify(growth, "\"gmv\"", "", time + wrong, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
    }

    @Test
    void crossFactFollowUpRetainsTheConfirmedTimeGrain() {
        var demo = MODEL.current(USER);
        var trade = demo.dataset("ds_trade").orElseThrow();
        var secondary =
                new Dataset(
                        "ds_refunds",
                        "退款汇总",
                        trade.domain(),
                        trade.type(),
                        trade.grain(),
                        trade.dataSource(),
                        trade.baseTable(),
                        trade.baseAlias(),
                        trade.joins(),
                        trade.timeField(),
                        trade.freshnessSla(),
                        trade.fields(),
                        null,
                        null);
        var builder = demo.toBuilder().putDataset(secondary);
        for (String key : java.util.List.of("gmv", "refund_amount")) {
            var metric = demo.metric(key).orElseThrow();
            var c = demo.caliber(metric.defaultCaliber()).orElseThrow();
            builder.putCaliber(
                    new MetricCaliber(
                            c.id(),
                            c.metric(),
                            c.version(),
                            key.equals("gmv") ? trade.key() : secondary.key(),
                            c.aggregation(),
                            null,
                            null,
                            java.util.List.of(),
                            c.timeField(),
                            c.additivity(),
                            c.scenario(),
                            null,
                            null,
                            c.status(),
                            c.approver(),
                            null,
                            null));
        }
        var repo = new InMemorySemanticRepository(builder.build());
        var queries = service(repo);
        var result =
                SemanticIntentVerifier.verify(
                        "本月按天汇总GMV和退款金额",
                        crossFactIntent("this_month", false, ",\"grain\":\"day\""),
                        repo.current(USER),
                        USER,
                        Turn.NEW,
                        queries);
        assertThat(result).isInstanceOf(ParseOutcome.Understood.class);
        var turn = new Turn(((ParseOutcome.Understood) result).frame(), null);
        var follow =
                SemanticIntentVerifier.verify(
                        "上月呢",
                        crossFactIntent("last_month", true, ""),
                        repo.current(USER),
                        USER,
                        turn,
                        queries);
        assertThat(follow)
                .isInstanceOfSatisfying(
                        ParseOutcome.Understood.class,
                        answer -> {
                            assertThat(answer.frame().grain()).isEqualTo("day");
                            assertThat(answer.frame().range()).isEqualTo("last_month");
                            assertThat(queries.execute(answer.query(), USER).rows()).isNotEmpty();
                        });
        assertThatThrownBy(() ->
                        SemanticIntentVerifier.verify(
                                "本月GMV和退款金额",
                                crossFactIntent("this_month", false, ""),
                                repo.current(USER),
                                USER,
                                Turn.NEW,
                                queries))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    private static SemanticIntent crossFactIntent(
            String range, boolean followUp, String extraTime) {
        return SemanticIntent.parse(
                        JSON.readTree(
                                """
                                {"status":"EXECUTABLE","follow_up":%s,"intent":{"metrics":["gmv","refund_amount"],
                                 "cross_fact":true,"time":{"range":"%s"%s}}}
                                """
                                        .formatted(followUp, range, extraTime)))
                .orElseThrow();
    }

    @Test
    void ordinaryQueriesCannotSwapOmitOrInsertMetrics() {
        String month = ",\"time\":{\"range\":\"this_month\"}";
        String text = "本月各渠道GMV";
        assertThat(verify(text, "\"gmv\"", "", month, Turn.NEW).frame().metrics())
                .containsExactly("gmv");
        assertThatThrownBy(() -> verify(text, "\"order_cnt\"", "", month, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text, "\"gmv\",\"order_cnt\"", "", month, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text + "和订单数", "\"gmv\"", "", month, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void ordinaryGroupsCannotBeTruncatedOrReorderedWithoutEvidence() {
        String order =
                ",\"time\":{\"range\":\"this_month\"},\"order_by\":[{\"field\":\"gmv\",\"desc\":true}]";
        String ranked = order + ",\"limit\":1";
        String text = "本月各渠道GMV";
        assertThatThrownBy(() -> verify(text, "\"gmv\"", "", ranked, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text, "\"gmv\"", "", order, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text + "前2名", "\"gmv\"", "", ranked, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        var top = verify(text + "前1名", "\"gmv\"", "", ranked, Turn.NEW);
        assertThat(top.query().limit()).isEqualTo(1);
        assertThat(
                        verify(
                                        "上月呢",
                                        "\"gmv\"",
                                        "",
                                        ",\"time\":{\"range\":\"last_month\"}",
                                        new Turn(top.frame(), null))
                                .query()
                                .limit())
                .isEqualTo(1);
    }

    private static ParseOutcome.Understood single(String text, String expression, Turn turn) {
        return verify(text, "\"gmv\"", expression, "", turn);
    }

    @ParameterizedTest
    @ValueSource(strings = {"falls(gmv,2)", "rises(gmv,2)"})
    void cannotTurnAnOrdinarySeriesIntoAFilteredSubset(String expression) {
        String time = ",\"time\":{\"range\":\"last_n_days\",\"n\":3,\"grain\":\"day\"}";
        String text = "近3天各渠道按天统计经营金额";
        var normal = verify(text, "\"gmv\"", "", time, Turn.NEW);
        assertThat(normal.query().having()).isNull();
        assertThat(QUERIES.execute(normal.query(), USER).rows()).isNotEmpty();
        assertThatThrownBy(() -> verify(text, "\"gmv\"", expression, time, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class)
                .hasMessageContaining("连续变化");
    }

    @Test
    void streakRequiresDirectionCountAndMatchingGrainIncludingOnFollowUp() {
        String question = "各渠道GMV连续2天下降";
        var answer = single(question, "falls(gmv,2)", Turn.NEW);
        var previous = answer.frame();
        assertThat(previous.extra().streak()).isEqualTo(new Extra.Streak(2, true, "day"));
        assertThat(previous.grain()).isEqualTo("day");
        assertThat(previous.dates()).isEqualTo(new Dates(DATE.minusDays(3), DATE.minusDays(1)));
        assertThat(answer.query().having()).isNotNull();
        var turn = new Turn(previous, null);
        assertThat(single("保留原条件", "", turn).query()).isEqualTo(answer.query());
        assertThatThrownBy(() -> single(question, "falls(gmv,3)", Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> single(question, "rises(gmv,2)", Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> single("保留原条件", "rises(gmv,2)", turn))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> single("去掉连续下降条件", "falls(gmv,2)", turn))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> single("各渠道订单数连续2天下降", "falls(gmv,2)", Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void onlyAsksForTheSpecifiedFormulaAndKeepsItsOperands() {
        String time = ",\"time\":{\"range\":\"this_month\"}";
        var share = verify("本月各渠道GMV占比", "\"gmv\"", "share(gmv)", time, Turn.NEW);
        assertThat(share.frame().calc()).isEqualTo(QuestionFrame.SHARE);
        var follow = new Turn(share.frame(), null);
        assertThat(single("保留原条件", "", follow).frame().calc()).isEqualTo(QuestionFrame.SHARE);
        assertThat(single("取消占比", "", follow).frame().calc()).isNull();
        assertThatThrownBy(() -> single("保留原条件", "daily(gmv)", follow))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify("本月各渠道经营金额", "\"gmv\"", "share(gmv)", time, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify("本月各渠道经营金额", "\"gmv\"", "daily(gmv)", time, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        var ratio =
                verify(
                        "本月各渠道订单数与GMV比率",
                        "\"order_cnt\",\"gmv\"",
                        "ratio(order_cnt,gmv)",
                        time,
                        Turn.NEW);
        assertThat(ratio.frame().calc()).isEqualTo(QuestionFrame.RATIO);
        assertThatThrownBy(() ->
                        verify(
                                "本月各渠道订单数与GMV比率",
                                "\"gmv\",\"order_cnt\"",
                                "ratio(gmv,order_cnt)",
                                time,
                                Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void rejectsUnclearLimitsAndStandaloneHallucinatedMetrics() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        assertThatThrownBy(() -> verify("本月各渠道GMV100万左右", "\"gmv\"", "", month, Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() ->
                        verify(
                                "本月哪些渠道GMV环比没有下降",
                                "\"gmv\"",
                                "",
                                ",\"time\":{\"range\":\"this_month\",\"compare\":\"mom\"}",
                                Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        for (String noMetric : java.util.List.of("本月各渠道", "本月各渠道怎么样")) {
            assertThatThrownBy(() -> verify(noMetric, "\"gmv\"", "", month, Turn.NEW))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
    }

    @Test
    void removeGroupFollowUpKeepsSurvivingDimensionAndRejectsRemovedOne() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        var both = grouped("本月按大区和渠道汇总GMV", "\"gmv\"", "", month, Turn.NEW, "\"area\",\"channel\"");
        var turn = new Turn(both.frame(), null);
        assertThat(grouped("去掉渠道分组", "\"gmv\"", "", "", turn, "\"area\"").frame().dimensions())
                .containsExactly("area");
        assertThatThrownBy(() -> grouped("去掉渠道分组", "\"gmv\"", "", "", turn, "\"channel\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void followUpWithRowOrHavingConditionPreservesOutputMetrics() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        var singleMetric = verify("本月各渠道GMV", "\"gmv\"", "", month, Turn.NEW);
        var rowFilter =
                ",\"row_filters\":[{\"field\":\"refund_amount\",\"op\":\"gt\",\"value\":100}]";
        assertThat(
                        verify(
                                        "单笔退款金额大于100",
                                        "\"gmv\"",
                                        "",
                                        rowFilter,
                                        new Turn(singleMetric.frame(), null))
                                .frame()
                                .metrics())
                .containsExactly("gmv");
        assertThatThrownBy(() ->
                        verify(
                                "单笔退款金额大于100",
                                "\"refund_amount\"",
                                "",
                                rowFilter,
                                new Turn(singleMetric.frame(), null)))
                .isInstanceOf(IntentBindings.VerificationException.class);

        var twoMetrics = verify("本月各渠道GMV和订单数", "\"gmv\",\"order_cnt\"", "", month, Turn.NEW);
        var having = ",\"having\":[{\"field\":\"gmv\",\"op\":\"gt\",\"value\":1000000}]";
        assertThat(
                        verify(
                                        "只看GMV超过100万元的",
                                        "\"gmv\",\"order_cnt\"",
                                        "",
                                        having,
                                        new Turn(twoMetrics.frame(), null))
                                .frame()
                                .metrics())
                .containsExactly("gmv", "order_cnt");
        assertThatThrownBy(() ->
                        verify(
                                "只看GMV超过100万元的",
                                "\"gmv\"",
                                "",
                                having,
                                new Turn(twoMetrics.frame(), null)))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void foreignExclusionFilterAndFilterOnlyDimensionMentionsPass() {
        var yesterday =
                ",\"time\":{\"range\":\"yesterday\"},"
                        + "\"row_filters\":[{\"field\":\"area\",\"op\":\"ne\",\"value\":\"华东\"}]";
        var en =
                verify(
                        "Show GMV by channel yesterday except east",
                        "\"gmv\"",
                        "",
                        yesterday,
                        Turn.NEW);
        assertThat(en.frame().excluded()).containsEntry("area", java.util.List.of("华东"));
        assertThatThrownBy(() ->
                        verify(
                                "Show GMV by channel yesterday except east",
                                "\"gmv\"",
                                "",
                                ",\"time\":{\"range\":\"yesterday\"}",
                                Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);

        var east =
                ",\"time\":{\"range\":\"this_month\"},"
                        + "\"row_filters\":[{\"field\":\"area\",\"op\":\"eq\",\"value\":\"华东\"}]";
        assertThat(grouped("本月华东大区的GMV", "\"gmv\"", "", east, Turn.NEW, "").frame().dimensions())
                .isEmpty();
        assertThat(
                        grouped("本月只看华东大区的各渠道GMV", "\"gmv\"", "", east, Turn.NEW, "\"channel\"")
                                .frame()
                                .dimensions())
                .containsExactly("channel");
        var notEast = east.replace("\"eq\"", "\"ne\"");
        assertThat(
                        grouped("本月排除华东大区的各渠道GMV", "\"gmv\"", "", notEast, Turn.NEW, "\"channel\"")
                                .frame()
                                .dimensions())
                .containsExactly("channel");
    }

    @Test
    void explicitChangeThresholdsSupportInheritedCompareRatiosAndChainedBounds() {
        var mom = ",\"time\":{\"range\":\"this_month\",\"compare\":\"mom\"}";
        var base = verify("本月各渠道GMV环比", "\"gmv\"", "", mom, Turn.NEW);
        var inherited =
                verify(
                        "上月各渠道GMV环比增长超过10%",
                        "\"gmv\"",
                        "",
                        ",\"time\":{\"range\":\"last_month\"},"
                            + "\"having\":[{\"field\":\"gmv_mom\",\"op\":\"gt\",\"value\":0.1}]",
                        new Turn(base.frame(), null));
        assertThat(inherited.frame().compare()).isEqualTo("mom");
        assertThat(inherited.frame().thresholds()).hasSize(1);

        var ratioPos =
                verify(
                        "本月各渠道退款金额占GMV的比例环比为正",
                        "\"refund_amount\",\"gmv\"",
                        "ratio(refund_amount,gmv)",
                        mom
                                + ",\"having\":[{\"field\":\"metric_ratio_mom_diff\",\"op\":\"gt\",\"value\":0}]",
                        Turn.NEW);
        assertThat(ratioPos.frame().thresholds()).hasSize(1);

        var ratioPp =
                verify(
                        "本月各渠道退款金额占GMV的比例环比上升超过2个百分点",
                        "\"refund_amount\",\"gmv\"",
                        "ratio(refund_amount,gmv)",
                        mom
                                + ",\"having\":[{\"field\":\"metric_ratio_mom_diff\",\"op\":\"gt\",\"value\":0.02}]",
                        Turn.NEW);
        assertThat(ratioPp.frame().thresholds())
                .containsExactly(
                        new Threshold(
                                QuestionFrame.RATIO_COLUMN,
                                "gt",
                                new java.math.BigDecimal("0.02"),
                                Threshold.POINTS));

        var ratioBound =
                verify(
                        "本月各渠道GMV/订单数超过100",
                        "\"gmv\",\"order_cnt\"",
                        "ratio(gmv,order_cnt)",
                        ",\"time\":{\"range\":\"this_month\"},"
                            + "\"having\":[{\"field\":\"metric_ratio\",\"op\":\"gt\",\"value\":100}]",
                        Turn.NEW);
        assertThat(ratioBound.frame().thresholds()).hasSize(1);

        var chained =
                verify(
                        "本月各渠道GMV环比增长超过10%但低于20%",
                        "\"gmv\"",
                        "",
                        mom
                                + ",\"having\":[{\"field\":\"gmv_mom\",\"op\":\"gt\",\"value\":0.1},"
                                + "{\"field\":\"gmv_mom\",\"op\":\"lt\",\"value\":0.2}]",
                        Turn.NEW);
        assertThat(chained.frame().thresholds()).hasSize(2);

        var mixed =
                verify(
                        "本月各渠道GMV和订单数，GMV超过100万元且环比增长超过10%",
                        "\"gmv\",\"order_cnt\"",
                        "",
                        mom
                                + ",\"having\":[{\"field\":\"gmv\",\"op\":\"gt\",\"value\":1000000},"
                                + "{\"field\":\"gmv_mom\",\"op\":\"gt\",\"value\":0.1}]",
                        Turn.NEW);
        assertThat(mixed.frame().thresholds()).hasSize(2);
    }

    @Test
    void preservesTopLimitOnSortFlipIsolatesStandaloneTurnAndKeepsBetweenHavingWithRowFilter() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        var ranked =
                verify(
                        "本月各渠道GMV前2名",
                        "\"gmv\"",
                        "",
                        month + ",\"order_by\":[{\"field\":\"gmv\",\"desc\":true}],\"limit\":2",
                        Turn.NEW);
        var turn = new Turn(ranked.frame(), null);
        assertThatThrownBy(() ->
                        verify(
                                "改为从低到高",
                                "\"gmv\"",
                                "",
                                ",\"order_by\":[{\"field\":\"gmv\",\"desc\":false}]",
                                turn))
                .isInstanceOf(IntentBindings.VerificationException.class);
        var flipped =
                verify(
                        "改为从低到高",
                        "\"gmv\"",
                        "",
                        ",\"order_by\":[{\"field\":\"gmv\",\"desc\":false}],\"limit\":2",
                        turn);
        assertThat(flipped.frame().top()).isEqualTo(2);
        assertThat(flipped.frame().ascending()).isTrue();

        // follow_up=false 时不能借用上一轮上下文放行未识别词「其他」。
        String standaloneJson =
                """
                {"status":"EXECUTABLE","follow_up":false,"intent":{"dataset":"ds_trade",
                 "metrics":["gmv"],"dimensions":["channel"],"time":{"range":"this_month"}}}
                """;
        assertThatThrownBy(() ->
                        SemanticIntentVerifier.verify(
                                "本月各渠道其他GMV",
                                SemanticIntent.parse(JSON.readTree(standaloneJson)).orElseThrow(),
                                MODEL.current(USER),
                                USER,
                                turn,
                                QUERIES))
                .isInstanceOf(IntentBindings.VerificationException.class);

        // 行筛选与汇总 BETWEEN 混用时不能丢弃 BETWEEN 汇总门槛。
        var rowAndBetween =
                month + ",\"row_filters\":[{\"field\":\"pay_amount\",\"op\":\"gt\",\"value\":100}]";
        assertThatThrownBy(() ->
                        verify(
                                "本月单笔支付金额大于100元的各渠道，GMV在10万元到50万元之间",
                                "\"gmv\"",
                                "",
                                rowAndBetween,
                                Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);
        var both =
                verify(
                        "本月单笔支付金额大于100元的各渠道，GMV在10万元到50万元之间",
                        "\"gmv\"",
                        "",
                        rowAndBetween
                                + ",\"having\":[{\"field\":\"gmv\",\"op\":\"gte\",\"value\":100000},"
                                + "{\"field\":\"gmv\",\"op\":\"lte\",\"value\":500000}]",
                        Turn.NEW);
        assertThat(both.frame().extra().rows()).hasSize(1);
        assertThat(both.frame().thresholds()).hasSize(2);
    }

    @Test
    void singleDatasetStillExecutesCompileVerification() {
        var demo = MODEL.current(USER);
        var c = demo.caliber(demo.metric("gmv").orElseThrow().defaultCaliber()).orElseThrow();
        var badCaliber =
                new MetricCaliber(
                        c.id(),
                        c.metric(),
                        c.version(),
                        c.dataset(),
                        c.aggregation(),
                        null,
                        null,
                        java.util.List.of(),
                        "missing_time_col",
                        c.additivity(),
                        c.scenario(),
                        null,
                        null,
                        c.status(),
                        c.approver(),
                        null,
                        null);
        var model = demo.toBuilder().putCaliber(badCaliber).build();
        // 单事实表查询必须经 compile 校验，不能因 !crossFact 短路跳过编译与权限/字段检查。
        String json =
                """
                {"status":"EXECUTABLE","follow_up":false,"intent":{"dataset":"ds_trade",
                 "metrics":["gmv"],"dimensions":["channel"],"time":{"range":"this_month"}}}
                """;
        assertThatThrownBy(() ->
                        SemanticIntentVerifier.verify(
                                "本月各渠道GMV",
                                SemanticIntent.parse(JSON.readTree(json)).orElseThrow(),
                                model,
                                USER,
                                Turn.NEW,
                                QUERIES))
                .isInstanceOf(IntentBindings.VerificationException.class)
                .hasMessageContaining("编译失败");
    }

    @Test
    void decreaseChangeThresholdsAndInclusiveSuffixesAreAccepted() {
        var mom = ",\"time\":{\"range\":\"this_month\",\"compare\":\"mom\"}";
        var drop =
                verify(
                        "本月各渠道GMV环比下降超过10%",
                        "\"gmv\"",
                        "",
                        mom + ",\"having\":[{\"field\":\"gmv_mom\",\"op\":\"lt\",\"value\":-0.1}]",
                        Turn.NEW);
        assertThat(drop.frame().thresholds())
                .containsExactly(
                        new Threshold(
                                "gmv", "lt", new java.math.BigDecimal("-0.1"), Threshold.CHANGE));
        assertThatThrownBy(() ->
                        verify(
                                "本月各渠道GMV环比下降超过10%",
                                "\"gmv\"",
                                "",
                                mom
                                        + ",\"having\":[{\"field\":\"gmv_mom\",\"op\":\"gt\",\"value\":0.1}]",
                                Turn.NEW))
                .isInstanceOf(IntentBindings.VerificationException.class);

        var below =
                verify(
                        "本月各渠道GMV环比增长10%以下",
                        "\"gmv\"",
                        "",
                        mom
                                + ",\"having\":[{\"field\":\"gmv_mom\",\"op\":\"gt\",\"value\":0},"
                                + "{\"field\":\"gmv_mom\",\"op\":\"lt\",\"value\":0.1}]",
                        Turn.NEW);
        assertThat(below.frame().thresholds()).hasSize(2);

        var ratioDrop =
                verify(
                        "本月各渠道退款金额占GMV的比例环比下降超过2个百分点",
                        "\"refund_amount\",\"gmv\"",
                        "ratio(refund_amount,gmv)",
                        mom
                                + ",\"having\":[{\"field\":\"metric_ratio_mom_diff\",\"op\":\"lt\",\"value\":-0.02}]",
                        Turn.NEW);
        assertThat(ratioDrop.frame().thresholds())
                .containsExactly(
                        new Threshold(
                                QuestionFrame.RATIO_COLUMN,
                                "lt",
                                new java.math.BigDecimal("-0.02"),
                                Threshold.POINTS));
    }

    @Test
    void foreignExclusionDoesNotInvertChineseOrPositiveForeignFilters() {
        var month = ",\"time\":{\"range\":\"this_month\"}";
        var ranked =
                verify(
                        "本月各渠道GMV前2名",
                        "\"gmv\"",
                        "",
                        month + ",\"order_by\":[{\"field\":\"gmv\",\"desc\":true}],\"limit\":2",
                        Turn.NEW);
        var eastEq = ",\"row_filters\":[{\"field\":\"area\",\"op\":\"eq\",\"value\":\"华东\"}]";
        var eastNe = ",\"row_filters\":[{\"field\":\"area\",\"op\":\"ne\",\"value\":\"华东\"}]";
        var cleared = verify("去掉排名限制看华东GMV", "\"gmv\"", "", eastEq, new Turn(ranked.frame(), null));
        assertThat(cleared.frame().filters()).containsEntry("area", java.util.List.of("华东"));
        assertThatThrownBy(() ->
                        verify(
                                "去掉排名限制看华东GMV",
                                "\"gmv\"",
                                "",
                                eastNe,
                                new Turn(ranked.frame(), null)))
                .isInstanceOf(IntentBindings.VerificationException.class);

        var mixedCn =
                month
                        + ",\"row_filters\":[{\"field\":\"area\",\"op\":\"ne\",\"value\":\"华东\"},"
                        + "{\"field\":\"channel\",\"op\":\"eq\",\"value\":\"直播\"}]";
        var cn = grouped("本月排除华东看直播GMV", "\"gmv\"", "", mixedCn, Turn.NEW, "");
        assertThat(cn.frame().excluded()).containsEntry("area", java.util.List.of("华东"));
        assertThat(cn.frame().filters()).containsEntry("channel", java.util.List.of("直播"));
        var invertedCn = mixedCn.replace("\"channel\",\"op\":\"eq\"", "\"channel\",\"op\":\"ne\"");
        assertThatThrownBy(() -> grouped("本月排除华东看直播GMV", "\"gmv\"", "", invertedCn, Turn.NEW, ""))
                .isInstanceOf(IntentBindings.VerificationException.class);

        String enMixed = "Show GMV by channel yesterday except east for APP";
        assertThat(IntentDerivation.foreignExcluded(enMixed, "east")).isTrue();
        assertThat(IntentDerivation.foreignExcluded(enMixed, "APP")).isFalse();
        String enBusiness = "Show business GMV by channel for east yesterday";
        assertThat(IntentDerivation.foreignExcluded(enBusiness, "east")).isFalse();
        String enUsing = "GMV using APP yesterday";
        assertThat(IntentDerivation.foreignExcluded(enUsing, "APP")).isFalse();
    }
}

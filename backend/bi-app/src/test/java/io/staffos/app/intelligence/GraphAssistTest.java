package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.app.config.GraphAssistSettings;
import io.staffos.app.config.GraphAssistSettings.Mode;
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
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GraphAssistTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 15);
    private static final SemanticModel MODEL = DemoModel.load(TODAY);
    private static final Scope SAM = DemoModel.steward("sam");

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final QueryService queries = queries();

    private static QueryService queries() {
        Clock clock = Clock.fixed(TODAY.atTime(10, 0).atZone(ZONE).toInstant(), ZONE);
        return new QueryService(
                new InMemorySemanticRepository(MODEL),
                new SemanticCompiler(new PermissionEngine(), new TimeResolver(clock, ZONE, 1)),
                new JdbcQueryExecutor(Map.of()),
                new ResultCache(clock, Duration.ofMinutes(5), 10),
                new ResultStore(10),
                QueryLimits.DEFAULTS,
                ObservationRegistry.NOOP);
    }

    private static ParseOutcome.Clarify baseline(String q) {
        var options =
                List.of("期末库存", "GMV", "退款金额", "订单数").stream()
                        .map(x -> new ParseOutcome.Clarify.Option(x, x))
                        .toList();
        return new ParseOutcome.Clarify("没有识别到要看的指标，你想看哪个指标？", "append", q, options);
    }

    private GraphAssist.Decision resolve(String q, SemanticModel model, Scope scope) {
        return new GraphAssist(new GraphAssistSettings(Mode.ACTIVE), queries, meters)
                .resolve(baseline(q), q, model, scope, new CatalogGraph(model, scope));
    }

    private GraphAssist.Decision resolve(String q) {
        return resolve(q, MODEL, SAM);
    }

    private static List<String> labels(GraphAssist.Decision d) {
        return d.reply().options().stream().map(ParseOutcome.Clarify.Option::label).toList();
    }

    @Test
    void everyConditionCountsIncludingValuesAndExclusions() {
        var both = resolve("上周按渠道和大区看一下");
        assertThat(both.status()).isEqualTo(GraphAssist.Status.NARROWED);
        assertThat(labels(both)).containsExactlyInAnyOrder("GMV", "订单数", "支付转化率", "退款金额");
        assertThat(both.reply().question()).contains("「渠道」", "「大区」");
        // 取值和排除同样是条件，原先只看维度名称。
        assertThat(labels(resolve("上周直播怎么样"))).isNotEmpty().doesNotContain("期末库存");
        assertThat(labels(resolve("上周除了直播以外的情况"))).isNotEmpty().doesNotContain("期末库存");
        var only = resolve("上周数码怎么样");
        assertThat(labels(only)).containsExactly("期末库存");
        assertThat(only.reply().question()).contains("只有「期末库存」支持「品类」");
    }

    @Test
    void aQuestionAdministratorsCheckedComesFirst() {
        assertThat(labels(resolve("上周按渠道看一下")).getFirst()).isEqualTo("GMV");
        assertThat(labels(resolve("上周按大区看一下")).getFirst()).isEqualTo("支付转化率");
    }

    @Test
    void impossibleCombinationsSayWhatEachMetricSupports() {
        var d = resolve("上周各渠道各品类的情况");
        assertThat(d.status()).isEqualTo(GraphAssist.Status.PARTIAL);
        assertThat(d.reply().question())
                .contains("没有指标能同时支持「渠道」「品类」", "「期末库存」支持「品类」")
                .contains("支持「渠道」");
        assertThat(d.reply().options()).isNotEmpty();
    }

    @Test
    void unreadWordsOnlyRemoveWhatCannotAnswer() {
        var d = resolve("上周直播新客怎么样");
        assertThat(d.status()).isEqualTo(GraphAssist.Status.FILTERED);
        assertThat(labels(d)).containsExactly("GMV", "退款金额", "订单数");
    }

    /** 「进了多少台」不是库存。条件相符的唯一指标只在文字里说明，不做成一点就查的选项。 */
    @Test
    void aSoleMatchIsNotOfferedForWordsNobodyUnderstood() {
        String q = "上周数码进了多少台";
        var trade =
                new ParseOutcome.Clarify(
                        "你想看哪个指标？",
                        "append",
                        q,
                        List.of(new ParseOutcome.Clarify.Option("GMV", "GMV")));
        var d =
                new GraphAssist(new GraphAssistSettings(Mode.ACTIVE), queries, meters)
                        .resolve(trade, q, MODEL, SAM, new CatalogGraph(MODEL, SAM));
        assertThat(d.status()).isEqualTo(GraphAssist.Status.FILTERED);
        assertThat(d.reply().options()).isEmpty();
        assertThat(d.reply().question()).contains("没有读懂", "「品类」", "「期末库存」");
    }

    @Test
    void nothingChangesWithoutAConditionOrWithAMetric() {
        for (String q : List.of("看一下上周的数据", "上周各渠道的GMV", "渠道".repeat(151))) {
            var d = resolve(q);
            assertThat(d.status()).as(q).isEqualTo(GraphAssist.Status.UNCHANGED);
            assertThat(d.reply()).isEqualTo(baseline(q));
        }
    }

    @Test
    void hiddenMetricsAreNeitherOfferedNorNamed() {
        var east = resolve("上周各渠道各品类的情况", MODEL, DemoModel.analyst("lee", "华东"));
        assertThat(east.reply().question()).doesNotContain("期末库存", "品类");
        assertThat(labels(east)).doesNotContain("期末库存");
        var guest = resolve("上周按渠道看一下", MODEL, DemoModel.guest("guest"));
        assertThat(labels(guest)).containsExactlyInAnyOrder("订单数", "支付转化率");
        assertThat(guest.reply().question()).doesNotContain("GMV", "退款金额");
    }

    /** 目录很大时只试编译前 8 个，选项不超过 4 个。 */
    @Test
    void largeCatalogsStayBounded() {
        var gmv = MODEL.metric("gmv").orElseThrow();
        var caliber = MODEL.caliber(gmv.defaultCaliber()).orElseThrow();
        var builder = MODEL.toBuilder();
        for (int i = 0; i < 300; i++) {
            builder.putMetric(
                    new Metric(
                            "extra_" + i,
                            "经营额" + (char) ('甲' + i),
                            List.of(),
                            "",
                            gmv.domain(),
                            gmv.type(),
                            gmv.unit(),
                            gmv.format(),
                            gmv.polarity(),
                            caliber.id(),
                            gmv.owner(),
                            List.of(),
                            false));
        }
        var d = resolve("上周按渠道看一下", builder.build(), SAM);
        assertThat(d.status()).isEqualTo(GraphAssist.Status.NARROWED);
        assertThat(d.reply().options()).hasSizeLessThanOrEqualTo(4).isNotEmpty();
    }

    @Test
    void shadowOnlyCountsAndFailuresFallBack() {
        String q = "上周直播怎么样";
        var graph = new CatalogGraph(MODEL, SAM);
        var shadow = new GraphAssist(new GraphAssistSettings(Mode.SHADOW), queries, meters);
        assertThat(shadow.apply(baseline(q), q, MODEL, SAM, graph)).isEqualTo(baseline(q));
        assertThat(
                        meters.get("bi.graph.assist.decisions")
                                .tag("mode", "SHADOW")
                                .tag("status", "NARROWED")
                                .tag("changed", "true")
                                .counter()
                                .count())
                .isEqualTo(1);
        var active = new GraphAssist(new GraphAssistSettings(Mode.ACTIVE), queries, meters);
        // 维度不在图上时没有依据，目录图与语义模型不一致时出错，两种情况都保留原候选。
        var unused = new CatalogGraph(MODEL.toBuilder().removeDimension("channel").build(), SAM);
        assertThat(active.apply(baseline(q), q, MODEL, SAM, unused)).isEqualTo(baseline(q));
        assertThat(meters.find("bi.graph.assist.failures").counters()).isEmpty();
        var stale = MODEL.toBuilder().removeMetric("gmv").build();
        assertThat(active.apply(baseline(q), q, stale, SAM, graph)).isEqualTo(baseline(q));
        assertThat(meters.get("bi.graph.assist.failures").counter().count()).isEqualTo(1);
        var off = new GraphAssist(new GraphAssistSettings(Mode.OFF), queries, meters);
        double before = meters.get("bi.graph.assist.decisions").counters().size();
        assertThat(off.apply(baseline(q), q, MODEL, SAM, graph)).isEqualTo(baseline(q));
        assertThat(meters.get("bi.graph.assist.decisions").counters()).hasSize((int) before);
    }
}

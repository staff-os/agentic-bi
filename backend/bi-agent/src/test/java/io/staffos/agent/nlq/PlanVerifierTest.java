package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.nlq.ParsedRequest.Group;
import io.staffos.agent.nlq.ParsedRequest.Period;
import io.staffos.agent.nlq.ParsedRequest.Problem;
import io.staffos.agent.nlq.ParsedRequest.Span;
import io.staffos.agent.nlq.PlanVerifier.Difference;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlanVerifierTest {
    private static final Day TODAY = Day.plain(LocalDate.of(2026, 12, 15));
    private static final SemanticModel MODEL = DemoModel.load(TODAY.date());
    private static final List<String> TRADE = List.of("ds_trade");

    private static SemanticModel withAlias(String dimension, String alias) {
        var d = MODEL.dimension(dimension).orElseThrow();
        return MODEL.toBuilder()
                .putDimension(
                        new Dimension(
                                d.key(),
                                d.name(),
                                List.of(alias),
                                d.domain(),
                                d.type(),
                                d.parent(),
                                d.values()))
                .build();
    }

    private static ParsedRequest read(String text, SemanticModel model) {
        return RuleEvidence.read(text, model, DemoModel.steward("reader"), TRADE, TODAY);
    }

    private static BoundRequest bound(String text) {
        var evidence = read(text, withAlias("area", "region"));
        assertThat(evidence.problems()).isEmpty();
        return BoundRequest.bind(evidence).orElseThrow();
    }

    private static SemanticQuery query(String fields) {
        return new QueryParser()
                .parse(
                        "{\"version\":\"semq/v1\",\"dataset\":\"ds_trade\",\"metrics\":[\"gmv\"]"
                                + fields
                                + "}");
    }

    @Test
    void independentlyReadsOperationsAndProtectsNumeratorOrder() {
        var excluded = bound("上月排除华东的成交额");
        assertThat(excluded.reference().filters()).isEqualTo(FilterNode.leaf("area", "ne", "华东"));
        assertThat(PlanVerifier.check(excluded, bound("上月华东成交额").reference()))
                .containsExactly(Difference.FILTER);
        var trend = bound("上月按天看成交额同比");
        assertThat(trend.reference().time().grain()).isEqualTo("day");
        assertThat(trend.reference().time().compare()).containsExactly("yoy");
        var ratio = bound("上月成交额除以订单数");
        assertThat(ratio.reference().derived().getFirst().expr())
                .isEqualTo("ratio(gmv, order_cnt)");
        assertThat(PlanVerifier.check(ratio, bound("上月订单数除以成交额").reference()))
                .containsExactlyInAnyOrder(Difference.MEASURE, Difference.CALCULATION);
        assertThat(BoundRequest.bind(read("上月成交额除以订单数再翻倍", MODEL))).isEmpty();
    }

    @Test
    void englishAndChineseKeepTheSameRequirements() {
        var english = bound("GMV by region last month");
        var expected =
                query(
                        ",\"dimensions\":[\"area\"],\"time\":{\"range\":{\"relative\":\"last_month\"}}");
        assertThat(english.reference()).isEqualTo(expected);
        assertThat(bound("上月按大区看成交额").reference()).isEqualTo(expected);
        assertThat(bound("上个月 by region 看 GMV").reference()).isEqualTo(expected);
        assertThat(PlanVerifier.check(english, expected)).isEmpty();
        assertThat(english.evidence().select(Group.class))
                .containsExactly(new Group(new Span(7, 13), new Span(4, 6), "area"));
        assertThat(english.evidence().select(Period.class).getFirst().span())
                .isEqualTo(new Span(14, 24));
        // 别名只属于当前目录，不允许硬编码 region 对应哪个维度。
        assertThat(BoundRequest.bind(read("GMV by region last month", MODEL))).isEmpty();
        var other = read("GMV by region last month", withAlias("province", "region"));
        assertThat(other.select(Group.class).getFirst().dimension()).isEqualTo("province");
    }

    @Test
    void preservesOriginalUtf16OffsetsAfterFolding() {
        String text = "ＧＭＶ　 by  region last \t month";
        var request = bound(text).evidence();
        assertThat(request.select(ParsedRequest.Measure.class).getFirst().span().slice(text))
                .isEqualTo("ＧＭＶ");
        assertThat(request.select(Period.class).getFirst().span().slice(text))
                .isEqualTo("last \t month");
        String raw = "😀  0012";
        var normalized = NormalizedText.of(raw);
        assertThat(normalized.span(3, 7).slice(raw)).isEqualTo("0012");
        assertThatThrownBy(() -> normalized.span(0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Span(0, 99).slice(raw))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Span(1, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        new ParsedRequest(
                                request.sourceScope(),
                                request.language(),
                                1,
                                request.requirements(),
                                List.of(),
                                java.util.Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request.requirements().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsLostOrInventedRequirementsSeparately() {
        var wanted = bound("上月按大区看成交额");
        var replaced =
                query(
                        ",\"time\":{\"range\":{\"relative\":\"last_week\"}},"
                            + "\"limit\":5,\"order_by\":[{\"field\":\"gmv\",\"desc\":true}],"
                            + "\"filters\":{\"field\":\"area\",\"op\":\"eq\",\"value\":\"华东\"}");
        assertThat(PlanVerifier.check(wanted, replaced))
                .containsExactlyInAnyOrder(
                        Difference.GROUP,
                        Difference.TIME,
                        Difference.LIMIT,
                        Difference.ORDER,
                        Difference.FILTER);
        var changed =
                new QueryParser()
                        .parse(
                                """
                                {"version":"semq/v1","dataset":"ds_trade","metrics":["order_cnt"],"dimensions":["area"],
                                "time":{"range":{"relative":"last_month"}}}
                                """);
        assertThat(PlanVerifier.check(wanted, changed)).containsExactly(Difference.MEASURE);
    }

    @Test
    void keepsFieldValuePairsAndScope() {
        var wanted = bound("上月华东直播成交额");
        var east = FilterNode.leaf("area", "eq", "华东");
        var live = FilterNode.leaf("channel", "eq", "直播");
        assertThat(PlanVerifier.check(wanted, filtered(FilterNode.and(List.of(live, east)))))
                .isEmpty();
        assertThat(PlanVerifier.check(wanted, filtered(FilterNode.or(List.of(east, live)))))
                .containsExactly(Difference.FILTER);
        assertThat(
                        PlanVerifier.check(
                                wanted,
                                filtered(
                                        FilterNode.and(
                                                List.of(
                                                        FilterNode.leaf("channel", "eq", "华东"),
                                                        FilterNode.leaf("area", "eq", "直播"))))))
                .containsExactly(Difference.FILTER);
        assertThat(PlanVerifier.check(wanted, filtered(east))).containsExactly(Difference.FILTER);
    }

    private static SemanticQuery filtered(FilterNode filters) {
        var q = query(",\"time\":{\"range\":{\"relative\":\"last_month\"}}");
        return new SemanticQuery(
                q.version(),
                q.dataset(),
                q.metrics(),
                List.of(),
                List.of(),
                filters,
                null,
                q.time(),
                List.of(),
                null,
                null);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "GMV by region last month excluding refunds",
                "GMV by region last month last week",
                "上月华东或华南成交额",
                "上月按大区看签约前成交额",
                "GMV by region",
                "last month notgmv",
                "上月按渠道按大区成交额",
                "上月成交额和订单数",
                "上月成交额不要查",
                "Explain GMV by region last month"
            })
    void missingAmbiguousOrUnsupportedNeverMatches(String text) {
        var request = read(text, withAlias("area", "region"));
        assertThat(BoundRequest.bind(request)).isEmpty();
    }

    @Test
    void languageFlagsAndDatasetRestrictionsAreIndependent() {
        String question = "GMV by region last month";
        assertThat(read(question, MODEL).language()).isEqualTo(ParsedRequest.Language.EN);
        assertThat(read("上月成交额", MODEL).language()).isEqualTo(ParsedRequest.Language.ZH);
        assertThat(read("上月 GMV", MODEL).language()).isEqualTo(ParsedRequest.Language.MIXED);
        assertThat(read("上月不要查成交额", MODEL).problems()).contains(Problem.NO_EXECUTE);
        var outside =
                RuleEvidence.read(
                        "上月成交额", MODEL, DemoModel.steward("reader"), List.of("ds_other"), TODAY);
        assertThat(outside.select(ParsedRequest.Measure.class)).isEmpty();
        assertThat(BoundRequest.bind(outside)).isEmpty();
        assertThat(read("上月成交额" + " ".repeat(513), MODEL).problems())
                .containsExactly(Problem.TOO_LONG);
    }

    @Test
    void rejectsUnavailableMetricsAndKeepsUnmatchedWords() {
        var guest = RuleEvidence.read("上月成交额", MODEL, DemoModel.guest("guest"), TRADE, TODAY);
        assertThat(guest.select(ParsedRequest.Measure.class)).isEmpty();
        assertThat(BoundRequest.bind(guest)).isEmpty();
        String question = "上月签约前成交额";
        var missing = read(question, MODEL);
        assertThat(missing.unresolved()).extracting(s -> s.slice(question)).containsExactly("签约前");
        assertThat(read("近0天成交额", MODEL).problems()).isNotEmpty();
        assertThat(bound("近7天成交额").reference().time().range())
                .isEqualTo(TimeRange.relative("last_n_days", 7));
    }

    @Test
    void flagsChangedDatasetProjectionAndHavingEvenWithTheSameMetric() {
        var wanted = bound("上月成交额");
        var modified =
                new QueryParser()
                        .parse(
                                """
                                {"version":"semq/v1","metrics":["gmv"],"time":{"range":{"relative":"last_month"}},
                                "derived":[{"name":"p","expr":"share(gmv)"}],"having":{"field":"gmv","op":"gt","value":3},
                                "options":{"rollup":"total"}}
                                """);
        assertThat(PlanVerifier.check(wanted, modified))
                .containsExactlyInAnyOrder(
                        Difference.DATASET,
                        Difference.HAVING,
                        Difference.CALCULATION,
                        Difference.OPTIONS);
    }

    @Test
    void rejectsInconsistentTimeAndMissingRollingCount() {
        var span = new Span(0, 2);
        assertThatThrownBy(() -> new Period(span, TimeRange.relative("last_n_days", null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        new Period(
                                span, TimeRange.absolute(TODAY.date(), TODAY.date().minusDays(1))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        new Period(
                                span, new TimeRange("last_week", null, TODAY.date(), TODAY.date())))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.event.EventType;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionCheck.Aspect;
import io.staffos.agent.nlq.QuestionCheck.Mode;
import io.staffos.agent.nlq.QuestionCheck.Result;
import io.staffos.agent.nlq.QuestionCheck.Status;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import java.util.EnumMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QuestionEvidenceTest {
    private static final Scope USER = DemoModel.steward("qa");
    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL =
            F.semantics.update(b -> {
                BusinessMeasuresTest.add(b, "records_total", "业务记录数", "条", "dt", AggFunction.COUNT);
                BusinessMeasuresTest.add(b, "volume", "运营数量", "件", "order_cnt", AggFunction.SUM);
                BusinessMeasuresTest.add(
                        b, "delivery", "运费", "元", "refund_amount", AggFunction.SUM);
                return b;
            });

    private static final String PLAN =
            """
            {"version":"semq/v1","metrics":["delivery"],"dimensions":["channel"],"time":{"range":"last_month"},
            "filters":{"field":"order_cnt","op":"gt","value":100},
            "having":{"field":"delivery","op":"gt","value":20000.00}}
            """;
    private static final String TEXT = "上月按渠道统计运费，单笔运营数量超过100件，只保留合计超过2万元";

    private static final String SIMPLE =
            """
            {"version":"semq/v1","metrics":["gmv"],"dimensions":["area"],
             "time":{"range":"last_month"},"order_by":[{"field":"gmv","desc":true}],"limit":3}
            """;

    private static SemanticQuery parse(String json) {
        return new QueryParser().parse(json);
    }

    private static QuestionCheck.Report check(String text, String json) {
        return QuestionCheck.audit(F.queries, text, MODEL, USER, null, parse(json));
    }

    @Test
    void comparesBothThresholdsInDeclaredUnitsWithoutUsingTheCandidateAsEvidence() {
        var ok = check(TEXT, PLAN);
        assertThat(ok.result()).isEqualTo(Result.CONSISTENT);
        assertThat(ok.items())
                .hasSize(Aspect.values().length)
                .containsEntry(Aspect.PERIOD, Status.MATCHED)
                .containsEntry(Aspect.TIME_ROLE, Status.MATCHED)
                .containsEntry(Aspect.GROUP, Status.MATCHED)
                .containsEntry(Aspect.METRIC, Status.MATCHED)
                .containsEntry(Aspect.ROW, Status.MATCHED)
                .containsEntry(Aspect.HAVING, Status.MATCHED)
                .containsEntry(Aspect.UNIT, Status.MATCHED)
                .containsEntry(Aspect.ORDER, Status.UNCOVERED);
        var wrong = check(TEXT, PLAN.replace("100", "101").replace("20000.00", "2"));
        assertThat(wrong.items())
                .containsEntry(Aspect.ROW, Status.CONFLICT)
                .containsEntry(Aspect.HAVING, Status.CONFLICT)
                .containsEntry(Aspect.UNIT, Status.CONFLICT);
        assertThat(check(TEXT, PLAN.replace("gt", "gte")).items())
                .containsEntry(Aspect.ROW, Status.CONFLICT)
                .containsEntry(Aspect.HAVING, Status.CONFLICT);
        var swapped =
                PLAN.replace("filters", "temp")
                        .replace("having", "filters")
                        .replace("temp", "having");
        assertThat(check(TEXT, swapped).items())
                .containsEntry(Aspect.ROW, Status.CONFLICT)
                .containsEntry(Aspect.HAVING, Status.CONFLICT);
        assertThat(check(TEXT, PLAN.replace("\"order_cnt\"", "\"refund_amount\"")).items())
                .containsEntry(Aspect.ROW, Status.CONFLICT);
        assertThat(check(TEXT, PLAN.replace("\"value\":100", "\"value\":100.0")).items())
                .containsEntry(Aspect.ROW, Status.MATCHED);
        assertThat(check(TEXT.replace("单笔运营数量", "单笔未定义列"), PLAN).items())
                .containsEntry(Aspect.ROW, Status.UNCOVERED)
                .containsEntry(Aspect.UNIT, Status.UNCOVERED);
    }

    @Test
    void missingAndOptionalPredicatesAreNotTreatedAsMatchingThresholds() {
        var row = "{\"field\":\"order_cnt\",\"op\":\"gt\",\"value\":100}";
        var total = "{\"field\":\"delivery\",\"op\":\"gt\",\"value\":20000.00}";
        var dropped = check(TEXT, PLAN.replace("\"filters\":" + row + ",", ""));
        assertThat(dropped.items())
                .containsEntry(Aspect.ROW, Status.CONFLICT)
                .containsEntry(Aspect.HAVING, Status.MATCHED)
                .containsEntry(Aspect.UNIT, Status.UNCOVERED);
        assertThat(check(TEXT, PLAN.replace("\"having\":" + total, "\"limit\":5")).items())
                .containsEntry(Aspect.ROW, Status.MATCHED)
                .containsEntry(Aspect.HAVING, Status.CONFLICT);
        var alternatives =
                PLAN.replace(row, "{\"or\":[" + row + ", " + row.replace("100", "1") + "]}");
        assertThat(check(TEXT, alternatives).items()).containsEntry(Aspect.ROW, Status.CONFLICT);
        assertThat(check(TEXT.replace("100件", "100元"), PLAN).items())
                .containsEntry(Aspect.UNIT, Status.UNCOVERED);
    }

    @Test
    void verifiesTheBoundWithoutRequestingAnyBusinessRows() {
        var reads = new AtomicInteger();
        var fixture =
                new AgentFixture(
                        null, HolidayCalendar.NONE, QualityLookup.NONE, reads::incrementAndGet);
        var q = parse(PLAN.replace("20000.00", "2000"));
        for (var mode : Mode.values()) {
            var report = new QuestionCheck(mode, result -> {});
            assertThat(report.verify(fixture.queries, TEXT, MODEL, USER, null, q) != null)
                    .isEqualTo(mode == Mode.ACTIVE);
        }
        assertThat(reads).hasValue(0);
    }

    @Test
    void reportsAllLostRequirementsAndAcceptsEquivalentDates() {
        var text = "上月按大区看成交额前3";
        var ok =
                check(
                        text,
                        SIMPLE.replace(
                                "\"last_month\"",
                                "{\"start\":\"2026-11-01\",\"end\":\"2026-11-30\"}"));
        assertThat(ok.items())
                .containsEntry(Aspect.ORDER, Status.MATCHED)
                .containsEntry(Aspect.GROUP, Status.MATCHED)
                .containsEntry(Aspect.PERIOD, Status.MATCHED);
        var lost =
                check(
                        text,
                        SIMPLE.replace("last_month", "last_week")
                                .replace("true", "false")
                                .replace("area", "channel")
                                .replace("gmv", "delivery"));
        assertThat(lost.items())
                .containsEntry(Aspect.PERIOD, Status.CONFLICT)
                .containsEntry(Aspect.GROUP, Status.CONFLICT)
                .containsEntry(Aspect.METRIC, Status.CONFLICT)
                .containsEntry(Aspect.ORDER, Status.CONFLICT);
        assertThat(check(text, SIMPLE.replace("3", "4")).items())
                .containsEntry(Aspect.ORDER, Status.CONFLICT);
        assertThat(
                        check(
                                        text,
                                        SIMPLE.replace(
                                                "\"range\"",
                                                "\"field\":\"another_date\",\"range\""))
                                .items())
                .containsEntry(Aspect.TIME_ROLE, Status.CONFLICT);
        assertThat(check("上月业务记录数", SIMPLE.replace("gmv", "records_total")).items())
                .containsEntry(Aspect.IDENTITY, Status.MATCHED);
        assertThat(check("上月业务记录数", SIMPLE).items())
                .containsEntry(Aspect.IDENTITY, Status.CONFLICT);
    }

    @Test
    void acceptsOneCompleteCalendarBucketButNotAnExtraBreakdown() {
        var text = "上月按大区看成交额前3";
        var one =
                SIMPLE.replace(
                        "\"range\":\"last_month\"",
                        "\"grain\":\"month\",\"range\":{\"relative\":\"last_n_months\",\"n\":1}");
        assertThat(check(text, one).items()).containsEntry(Aspect.PERIOD, Status.MATCHED);
        assertThat(check(text, one.replace("\"month\"", "\"day\"")).items())
                .containsEntry(Aspect.PERIOD, Status.CONFLICT);
        assertThat(check(text, one.replace("\"n\":1", "\"n\":2")).items())
                .containsEntry(Aspect.PERIOD, Status.CONFLICT);
        var week = one.replace("month", "week");
        assertThat(check(text.replace("上月", "上周"), week).items())
                .containsEntry(Aspect.PERIOD, Status.MATCHED);
        assertThat(check(text.replace("上月", "上周"), week.replace("\"n\":1", "\"n\":2")).items())
                .containsEntry(Aspect.PERIOD, Status.CONFLICT);
    }

    @Test
    void changesOnlyPeriodAndCannotFlattenAlternativePairs() {
        var base = parse(PLAN);
        var next =
                parse(
                        PLAN.replace("last_month", "last_week")
                                .replace("100", "110")
                                .replace("20000.00", "10"));
        var audit = QuestionCheck.audit(F.queries, "改看上周", MODEL, USER, base, next);
        assertThat(audit.result()).isEqualTo(Result.CONTINUATION);
        assertThat(audit.items())
                .containsEntry(Aspect.ROW, Status.CONFLICT)
                .containsEntry(Aspect.HAVING, Status.CONFLICT)
                .containsEntry(Aspect.PERIOD, Status.MATCHED);
        var pairs = check("上月大区为华东且渠道为直播或者大区为华南且渠道为搜索，按渠道看运费", PLAN);
        assertThat(pairs.result()).isEqualTo(Result.PAIR);
        assertThat(pairs.items()).containsEntry(Aspect.MEMBER, Status.CONFLICT);
    }

    @Test
    void evidenceContainsNoLiteralsAndUnknownInputIsNeverSuccess() {
        for (String text : new String[] {"未核实的维度与私有短语", "问".repeat(181), "上月按大区看成交额另有未知条件"}) {
            var report = check(text, SIMPLE);
            assertThat(report.result()).isEqualTo(Result.UNCOVERED);
            assertThat(report.items().values()).containsOnly(Status.UNCOVERED);
            assertThat(report.toString()).doesNotContain(text, "gmv", "area", "last_month");
            assertThatThrownBy(() -> report.items().clear())
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    void onlyActiveStopsAnExplicitLossAndObserversDoNotAffectDecisions() {
        var text = "上月按大区看成交额";
        var wrong = parse(SIMPLE.replace("last_month", "last_week"));
        for (var mode : Mode.values()) {
            var items = new EnumMap<Aspect, Status>(Aspect.class);
            var check =
                    new QuestionCheck(
                            mode,
                            result -> {},
                            (aspect, status) -> {
                                items.put(aspect, status);
                                throw new IllegalStateException();
                            });
            assertThat(check.verify(F.queries, text, MODEL, USER, null, wrong) != null)
                    .isEqualTo(mode == Mode.ACTIVE);
            if (mode == Mode.OFF) {
                assertThat(items).isEmpty();
            } else {
                assertThat(items)
                        .hasSize(Aspect.values().length)
                        .containsEntry(Aspect.PERIOD, Status.CONFLICT);
            }
            var reads = new AtomicInteger();
            var reply =
                    new ParseOutcome.Understood(
                            wrong, QuestionFrame.fromQuery(wrong, java.util.List.of()), "model");
            var fixture =
                    new AgentFixture(
                            (question, model, scope) -> reply,
                            HolidayCalendar.NONE,
                            QualityLookup.NONE,
                            reads::incrementAndGet);
            fixture.agent.queryChecks(mode, ignored -> {});
            var session = fixture.agent.createSession(USER, "日期核对").id();
            fixture.agent.ask(session, text, USER);
            var events = fixture.events.after(session, 0).stream().map(e -> e.type()).toList();
            if (mode == Mode.ACTIVE) {
                assertThat(events)
                        .contains(EventType.CLARIFICATION)
                        .doesNotContain(EventType.ANSWER);
                assertThat(reads).hasValue(0);
            } else {
                assertThat(events).contains(EventType.ANSWER);
                assertThat(reads.get()).isPositive();
            }
        }
    }
}

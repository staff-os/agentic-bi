package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.query.demo.DemoModel;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class SemanticIntentInputTest {
    private static final LanguageCatalog CATALOG = catalog();

    private static LanguageCatalog catalog() {
        var model = DemoModel.load(LocalDate.of(2026, 12, 15));
        var d = model.dimension("area").orElseThrow();
        var grouped =
                new io.staffos.semantic.model.Dimension(
                        d.key(),
                        d.name(),
                        java.util.List.of("天线类型"),
                        d.domain(),
                        d.type(),
                        d.parent(),
                        d.values());
        return new LanguageCatalog(
                model.toBuilder().putDimension(grouped).build(), DemoModel.steward("sam"), false);
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static SemanticIntent parse(String conditions) {
        return SemanticIntent.parse(
                        JSON.readTree(
                                """
                                {"status":"EXECUTABLE","intent":{"metrics":["amount"],%s}}
                                """
                                        .formatted(conditions)))
                .orElseThrow();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "\"row_filters\":[null]",
                "\"row_filters\":false",
                "\"row_filters\":[{\"field\":\"city\",\"op\":\"in\",\"value\":[\"a\",null]}]",
                "\"row_filters\":[{\"field\":\"city\",\"op\":\"in\",\"value\":[[\"a\"]]}]",
                "\"filters\":{\"field\":\"city\",\"op\":\"eq\",\"value\":null}",
                "\"dimensions\":[\"city\",{}]",
                "\"time\":{\"compare\":[\"mom\",\"yoy\"]}",
                "\"having\":[false]",
                "\"limit\":1.5",
                "\"order_by\":[{\"field\":\"amount\",\"direction\":\"asc\",\"desc\":true}]",
                "\"derived\":[{\"name\":\"share\"}]"
            })
    void rejectsIncompleteRequirements(String conditions) {
        assertThatThrownBy(() -> parse(conditions)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"is_null", "is_not_null"})
    void explicitNullCheckNeedsNoValue(String op) {
        String filter = "\"row_filters\":[{\"field\":\"city\",\"op\":\"" + op + "\"";
        var intent = parse(filter + "}]");
        var query = intent.query();
        assertThat(query).isNotNull();
        assertThat(query.rowFilters()).hasSize(1);
        assertThat(query.rowFilters().getFirst().op()).isEqualTo(op);
        assertThat(query.rowFilters().getFirst().value()).isNull();
        assertThatThrownBy(() -> parse(filter + ",\"value\":1}]"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void periodRequiresAnIndependentMatch() {
        String question = "sales last month";
        assertThat(verify(question, "last_month").relative()).isEqualTo("last_month");
        assertThatThrownBy(() -> verify(question, "this_year"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify("sales last month or this month", "this_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"上月或本月的销售额", "上月销售额 or this week", "sales last month 或本周"})
    void cannotSelectOneOfMultiplePeriods(String text) {
        assertThatThrownBy(() -> verify(text, "last_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void checksBothRollingCountAndUnit() {
        var text = "sales last 7 days";
        assertThat(verify(text, "last_n_days", ",\"n\":7").n()).isEqualTo(7);
        assertThat(verify("近3天按天统计销售额", "last_n_days", ",\"n\":3,\"grain\":\"day\"").n())
                .isEqualTo(3);
        assertThatThrownBy(() -> verify(text, "last_n_days", ",\"n\":8"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text, "last_n_weeks", ",\"n\":7"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"yoy", "dod", "mom"})
    void unsupportedQuarterlyComparisonCannotBeReplaced(String mode) {
        assertThatThrownBy(
                        () -> verify("本季度销售额环比", "this_quarter", ",\"compare\":\"" + mode + "\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThat(verify("本月销售额环比", "this_month", ",\"compare\":\"mom\"").compare())
                .isEqualTo("mom");
    }

    @Test
    void unresolvedTimeCannotBecomeAnUnrestrictedQuery() {
        assertThatThrownBy(() ->
                        IntentTimeVerifier.verify(
                                "前几天销售额",
                                null,
                                Turn.NEW,
                                false,
                                CATALOG,
                                () -> LocalDate.of(2026, 12, 15)))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify("前几天销售额", "yesterday"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(
                        () -> verify("近3个工作日销售额", "last_n_days", ",\"n\":3,\"days\":\"workday\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void noCalendarStillDistinguishesWorkingDaysAndOffDays() {
        assertThat(verify("上月非工作日销售额", "last_month", ",\"days\":\"offday\"").days())
                .isEqualTo("offday");
        assertThat(verify("上月工作日销售额", "last_month", ",\"days\":\"workday\"").days())
                .isEqualTo("workday");
        for (var text : new String[] {"上月非工作日销售额", "上月工作日和休息日销售额"}) {
            assertThatThrownBy(() -> verify(text, "last_month", ",\"days\":\"workday\""))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "sales this month compared to prior period",
                "sales this month vs the previous month"
            })
    void compareWithPreviousPeriodIsPartOfTheQuestion(String text) {
        assertThat(verify(text, "this_month", ",\"compare\":\"mom\"").compare()).isEqualTo("mom");
        assertThatThrownBy(() -> verify(text, "this_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text, "this_month", ",\"compare\":\"dod\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上月不含节假日销售额",
                "上月排除法定假日销售额",
                "上月节假日除外销售额",
                "sales last month excluding holidays"
            })
    void excludedDaysCannotBecomeAnInclusion(String text) {
        assertThatThrownBy(() -> verify(text, "last_month", ",\"days\":\"holiday\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text, "last_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void namedComparisonOverridesThePeriodDefault() {
        assertThat(verify("昨天GMV月环比", "yesterday", ",\"compare\":\"mom\"").compare())
                .isEqualTo("mom");
        assertThat(verify("上月销售额周环比", "last_month", ",\"compare\":\"wow\"").compare())
                .isEqualTo("wow");
        assertThatThrownBy(() -> verify("昨天GMV月环比", "yesterday", ",\"compare\":\"dod\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"sales last month on weekends", "sales last month on weekdays", "上月周末销售额"})
    void weekdaysAndWeekendsAreNotCalendarOverrides(String question) {
        for (var days : new String[] {"workday", "offday", "weekend"}) {
            assertThatThrownBy(() -> verify(question, "last_month", ",\"days\":\"" + days + "\""))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        assertThatThrownBy(() -> verify(question, "last_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void explicitGrainTakesPriorityOverTrendDefault() {
        var text = "去年按年销售额趋势";
        assertThat(verify(text, "last_year", ",\"grain\":\"year\"").grain()).isEqualTo("year");
        assertThatThrownBy(() -> verify(text, "last_year", ",\"grain\":\"week\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify("去年按月和按年销售额", "last_year", ",\"grain\":\"year\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"今年销售额", "年初至今销售额", "sales this year"})
    void yearToDateEndsOnBusinessDay(String text) {
        assertThat(verify(text, "ytd").relative()).isEqualTo("ytd");
        assertThatThrownBy(() -> absolute(text, "2026-01-01", "2026-12-31"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void sameCalendarPeriodCannotExtendARequestedCutoff() {
        assertThatThrownBy(() -> verify("本月销售额", "this_month", ",\"n\":1"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() ->
                        verify(
                                "本月销售额",
                                "last_month",
                                ",\"start\":\"2026-12-01\",\"end\":\"2026-12-15\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> absolute("本月销售额", "2026-12-01", "2026-12-31"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> absolute("本季度销售额", "2026-10-01", "2026-12-31"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void completeMultilingualIntervalsAreSinglePeriods() {
        String text = "show GMV from 2026-10-03 to 2026-10-09 by area";
        absolute(text, "2026-10-03", "2026-10-09");
        assertThatThrownBy(() -> absolute(text, "2026-10-03", "2026-10-03"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> absolute(text + " or yesterday", "2026-10-03", "2026-10-09"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void aRollingWindowKeepsItsComparisonEvenWhenDatesFillAMonth() {
        var spec =
                parse(
                                """
                                "time":{"start":"2026-02-01","end":"2026-02-28","compare":"pop"}
                                """)
                        .query();
        assertThat(spec).isNotNull();
        var result =
                IntentTimeVerifier.verify(
                        "近28天销售额环比",
                        spec.time(),
                        Turn.NEW,
                        false,
                        CATALOG,
                        () -> LocalDate.of(2026, 3, 1));
        assertThat(result.relative()).isEqualTo("last_n_days");
        assertThat(result.n()).isEqualTo(28);
        assertThat(result.compare()).isEqualTo("pop");
        assertThat(result.dates()).isNull();
    }

    @Test
    void namedWeekendDatesAreAbsoluteAndDoNotAuthorizeCalendarFiltering() {
        absolute("上星期六销售额", "2026-12-12", "2026-12-12");
        absolute("上星期日销售额", "2026-12-13", "2026-12-13");
        assertThatThrownBy(() -> absolute("上星期六销售额", "2026-12-13", "2026-12-13"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "sales last 3 workdays",
                "sales past three working days",
                "sales previous 7 business days",
                "sales last 3 holidays"
            })
    void cannotDiscardCountedCalendarWindows(String text) {
        var spec = parse("\"time\":{\"days\":\"workday\"}").query();
        assertThat(spec).isNotNull();
        assertThatThrownBy(() ->
                        IntentTimeVerifier.verify(
                                text,
                                spec.time(),
                                Turn.NEW,
                                false,
                                CATALOG,
                                () -> LocalDate.of(2026, 12, 15)))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() ->
                        IntentTimeVerifier.verify(
                                text,
                                null,
                                Turn.NEW,
                                false,
                                CATALOG,
                                () -> LocalDate.of(2026, 12, 15)))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"business days", "working days", "workdays"})
    void keepsTheCalendarKindEvenWithoutACount(String days) {
        var text = "sales last month on " + days;
        assertThat(verify(text, "last_month", ",\"days\":\"workday\"").days()).isEqualTo("workday");
        assertThatThrownBy(() -> verify(text, "last_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text, "last_month", ",\"days\":\"offday\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"trend", "trends", "over time"})
    void keepsRequiredTrendGrain(String word) {
        String text = "sales last 7 days " + word;
        assertThat(verify(text, "last_n_days", ",\"n\":7,\"grain\":\"day\"").grain())
                .isEqualTo("day");
        assertThatThrownBy(() -> verify(text, "last_n_days", ",\"n\":7"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text, "last_n_days", ",\"n\":7,\"grain\":\"year\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void followUpUsesPriorWindowForGranularityAndAdaptsComparisonWhenChanged() {
        var week =
                QuestionFrame.create(java.util.List.of("gmv"))
                        .period(null, "last_n_days", 7)
                        .build();
        assertThat(follow("看趋势", week, "\"grain\":\"day\"").grain()).isEqualTo("day");
        assertThatThrownBy(() -> follow("看趋势", week, "\"grain\":\"week\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        var compared = week.edit().period(null, "last_week", null).compare("wow").build();
        assertThat(follow("换成上个月", compared, "\"range\":\"last_month\"").compare())
                .isEqualTo("mom");
        assertThatThrownBy(() ->
                        follow("换成上个月", compared, "\"range\":\"last_month\",\"compare\":\"wow\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    private static IntentTimeVerifier.ResolvedTimeIntent follow(
            String text, QuestionFrame frame, String body) {
        var spec = parse("\"time\":{" + body + "}").query();
        assertThat(spec).isNotNull();
        return IntentTimeVerifier.verify(
                text,
                spec.time(),
                new Turn(frame, null),
                true,
                CATALOG,
                () -> LocalDate.of(2026, 12, 15));
    }

    @Test
    void separatesANamedReferenceFromTwoRequestedMonths() {
        var spec =
                parse(
                                "\"time\":{\"start\":\"2026-11-01\",\"end\":\"2026-11-30\",\"compare\":\"mom\"}")
                        .query();
        assertThat(spec).isNotNull();
        var result =
                IntentTimeVerifier.verify(
                        "11月GMV比10月",
                        spec.time(),
                        Turn.NEW,
                        false,
                        CATALOG,
                        () -> LocalDate.of(2026, 12, 15));
        assertThat(result.compare()).isEqualTo("mom");
        assertThatThrownBy(() -> absolute("11月GMV比10月", "2026-11-01", "2026-11-30"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> absolute("11月和10月GMV", "2026-11-01", "2026-11-30"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void unsupportedReferenceCannotDisappearFromAnOtherwiseValidPeriod() {
        String text = "本季度销售额比上季度";
        assertThatThrownBy(() -> verify(text, "this_quarter"))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text, "this_quarter", ",\"compare\":\"yoy\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThat(verify("本月销售额比上个月", "this_month", ",\"compare\":\"mom\"").compare())
                .isEqualTo("mom");
        assertThatThrownBy(() -> verify("销售额环比", "last_week"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void cancellationsCannotSwallowTheReplacementInTheSameTurn() {
        var frame =
                QuestionFrame.create(java.util.List.of("gmv"))
                        .period(null, "last_month", null)
                        .grain("month")
                        .compare("yoy")
                        .build();
        for (String text : new String[] {"不按月，改按周", "取消按月改按周"}) {
            assertThat(follow(text, frame, "\"grain\":\"week\"").grain()).isEqualTo("week");
            assertThatThrownBy(() -> follow(text, frame, ""))
                    .isInstanceOf(IntentBindings.VerificationException.class);
            assertThatThrownBy(() -> follow(text, frame, "\"grain\":\"month\""))
                    .isInstanceOf(IntentBindings.VerificationException.class);
        }
        assertThat(follow("取消同比，改看环比", frame, "\"compare\":\"mom\"").compare()).isEqualTo("mom");
        assertThatThrownBy(() -> follow("取消同比改看环比", frame, ""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThat(follow("去掉按月分组", frame, "").grain()).isNull();
        assertThat(follow("不看工作日，改看休息日", frame, "\"days\":\"offday\"").days()).isEqualTo("offday");
        assertThat(follow("不看工作日，改看休息日", frame, "\"days\":\"offday\"").grain()).isEqualTo("month");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "sales last 1000 days",
                "sales last 0 days",
                "sales last five weeks",
                "sales past 9999 months"
            })
    void unresolvedWindowsCannotDisappear(String text) {
        assertThatThrownBy(() ->
                        IntentTimeVerifier.verify(
                                text,
                                null,
                                Turn.NEW,
                                false,
                                CATALOG,
                                () -> LocalDate.of(2026, 12, 15)))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify(text + " or last month", "last_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "business days excluding a region",
                "business days except one city",
                "business days without returns"
            })
    void unrelatedExclusionsCannotNegateTheCalendar(String conditions) {
        var text = "sales last month on " + conditions;
        assertThat(verify(text, "last_month", ",\"days\":\"workday\"").days()).isEqualTo("workday");
        assertThatThrownBy(() -> verify(text, "last_month"))
                .isInstanceOf(IntentBindings.VerificationException.class);
    }

    @Test
    void publishedGroupPrefixIsNotATimeGrain() {
        var text = "yesterday 按天线类型分组查询 GMV";
        assertThat(verify(text, "yesterday").grain()).isNull();
        assertThatThrownBy(() -> verify(text, "yesterday", ",\"grain\":\"day\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThat(verify(text + "，按周统计", "yesterday", ",\"grain\":\"week\"").grain())
                .isEqualTo("week");
    }

    @Test
    void namedReferenceMustFitTheRequestedShift() {
        assertThatThrownBy(() -> verify("本月销售额比上周", "this_month", ",\"compare\":\"mom\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify("本周销售额比上月", "this_week", ",\"compare\":\"wow\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThatThrownBy(() -> verify("上月销售额比上月", "last_month", ",\"compare\":\"mom\""))
                .isInstanceOf(IntentBindings.VerificationException.class);
        assertThat(verify("本周销售额比上周", "this_week", ",\"compare\":\"wow\"").compare())
                .isEqualTo("wow");
        assertThat(verify("今天销售额比昨天", "today", ",\"compare\":\"dod\"").compare()).isEqualTo("dod");
    }

    private static void absolute(String text, String start, String end) {
        var spec = parse("\"time\":{\"start\":\"" + start + "\",\"end\":\"" + end + "\"}").query();
        assertThat(spec).isNotNull();
        IntentTimeVerifier.verify(
                text, spec.time(), Turn.NEW, false, CATALOG, () -> LocalDate.of(2026, 12, 15));
    }

    private static IntentTimeVerifier.ResolvedTimeIntent verify(String question, String range) {
        return verify(question, range, "");
    }

    private static IntentTimeVerifier.ResolvedTimeIntent verify(
            String question, String range, String extra) {
        var spec = parse("\"time\":{\"range\":\"" + range + "\"" + extra + "}").query();
        assertThat(spec).isNotNull();
        return IntentTimeVerifier.verify(
                question, spec.time(), Turn.NEW, false, CATALOG, () -> LocalDate.of(2026, 12, 15));
    }
}

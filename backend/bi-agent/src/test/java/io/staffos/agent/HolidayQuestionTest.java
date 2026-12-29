package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.TimeSpec;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Holidays and workdays once an administrator has imported 2025 and 2026. Today is 2026-12-15. */
class HolidayQuestionTest {
    private static final AgentFixture F = new AgentFixture(null, AgentFixture.holidays(2025, 2026));
    private static final Scope SAM = DemoModel.steward("sam");
    private final RuleBasedQuestionParser parser = new RuleBasedQuestionParser(F.queries);

    private ParseOutcome parse(String q, @Nullable QuestionFrame previous) {
        return previous == null
                ? parser.parse(q, F.semantics.current(), SAM)
                : parser.parse(q, F.semantics.current(), SAM, new Turn(previous, null));
    }

    private QuestionFrame ask(String q) {
        return then(null, q);
    }

    private QuestionFrame then(@Nullable QuestionFrame previous, String q) {
        ParseOutcome o = parse(q, previous);
        assertThat(o).as(q + " " + o).isInstanceOf(ParseOutcome.Understood.class);
        return ((ParseOutcome.Understood) o).frame();
    }

    private ParseOutcome.Clarify unsure(RuleBasedQuestionParser p, String q) {
        ParseOutcome o = p.parse(q, F.semantics.current(), SAM);
        assertThat(o).as(q + " " + o).isInstanceOf(ParseOutcome.Clarify.class);
        return (ParseOutcome.Clarify) o;
    }

    @ParameterizedTest
    @CsvSource({
        "国庆期间, 2026-10-01, 2026-10-07",
        "国庆节, 2026-10-01, 2026-10-07",
        "去年国庆, 2025-10-01, 2025-10-08",
        "2025年春节, 2025-01-28, 2025-02-04",
        "今年春节假期, 2026-02-15, 2026-02-23",
        "五一, 2026-05-01, 2026-05-05",
        "十一黄金周, 2026-10-01, 2026-10-07",
        "元旦假期, 2026-01-01, 2026-01-03",
        "元旦, 2026-01-01, 2026-01-01",
        "十一月, 2026-11-01, 2026-11-30",
    })
    void holidaysAreTheAnnouncedDaysOff(String words, LocalDate start, LocalDate end) {
        for (String q : new String[] {words + "的GMV", words + "华东各渠道GMV", words + "GMV同比"}) {
            if (words.contains("2025") || words.contains("去年")) {
                if (q.endsWith("同比")) {
                    continue;
                }
            }
            var dates = ask(q).dates();
            assertThat(dates).as(q).isNotNull();
            assertThat(dates.start()).as(q).isEqualTo(start);
            assertThat(dates.end()).as(q).isEqualTo(end);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "上个月工作日的GMV, workday, last_month",
        "上周工作日各渠道GMV, workday, last_week",
        "近30天休息日的订单数, offday, last_n_days",
        "上月非工作日GMV, offday, last_month",
        "今年法定节假日的GMV, holiday, ytd",
    })
    void aKindOfDayLimitsThePeriod(String q, String kind, String range) {
        QuestionFrame f = ask(q);
        assertThat(f.extra().days()).isEqualTo(kind);
        assertThat(f.range()).isEqualTo(range);
        TimeSpec time = f.toQuery().time();
        assertThat(time).isNotNull();
        assertThat(time.days()).isEqualTo(kind);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "近5个工作日的GMV",
                "上个月第一个工作日的GMV",
                "上个月每个工作日的GMV",
                "上个月不含节假日的GMV",
                "上个月工作日和休息日的GMV",
                "国庆前后的GMV",
                "上个月节假日的GMV",
                "去年中秋前一周的GMV",
            })
    void otherMeaningsAreAskedAbout(String q) {
        unsure(parser, q);
    }

    @Test
    void bareHolidaysOfferBothMeanings() {
        var c = unsure(parser, "上个月节假日的GMV");
        assertThat(c.options())
                .extracting(ParseOutcome.Clarify.Option::label)
                .containsExactly("法定节假日", "休息日（含周末）");
    }

    @Test
    void aDayTypeWithoutAPeriodIsNotAnImplicitRollingWindow() {
        for (String kind : new String[] {"工作日", "休息日", "法定节假日"}) {
            assertThat(unsure(parser, kind + "的GMV").question()).contains("范围", kind);
            assertThat(then(ask("上周GMV"), kind + "呢").range()).isEqualTo("last_week");
        }
    }

    @Test
    void aHolidayIsComparedWithTheSameHolidayLastYear() {
        QuestionFrame f = ask("国庆期间GMV同比");
        var range = f.toQuery().time().range();
        assertThat(range.lastYear())
                .isEqualTo(new TimeSpec.Span(LocalDate.of(2025, 10, 1), LocalDate.of(2025, 10, 8)));
        assertThat(ask("国庆期间GMV环比").compare()).isEqualTo("pop");
    }

    @Test
    void whatWasUnderstoodReadsBackTheSame() {
        for (String q : new String[] {"国庆期间GMV同比", "上个月工作日的GMV", "去年春节各渠道的订单数", "近30天休息日GMV"}) {
            QuestionFrame f = ask(q);
            String said = FrameText.standalone(f, F.semantics.current());
            assertThat(ask(said).toMap()).as(said).isEqualTo(f.toMap());
            assertThat(QuestionFrame.fromMap(f.toMap()).toMap()).as(q).isEqualTo(f.toMap());
        }
    }

    @Test
    void followUpsKeepTheKindOfDayUntilToldOtherwise() {
        QuestionFrame f = ask("上个月工作日的GMV");
        assertThat(then(f, "订单数呢").extra().days()).isEqualTo("workday");
        assertThat(then(f, "上周呢").extra().days()).isEqualTo("workday");
        assertThat(then(f, "休息日呢").extra().days()).isEqualTo("offday");
        assertThat(then(f, "不分工作日").extra().days()).isNull();
        assertThat(then(ask("国庆期间的GMV"), "春节呢").dates().start())
                .isEqualTo(LocalDate.of(2026, 2, 15));
    }

    @Test
    void yearsWithoutACalendarAreNamed() {
        var only = new AgentFixture(null, AgentFixture.holidays(2026));
        var p = new RuleBasedQuestionParser(only.queries);
        assertThat(unsure(p, "去年12月工作日的GMV").question()).contains("还没有导入 2025 年");
        assertThat(unsure(p, "国庆期间GMV同比").question()).contains("还没有导入 2025 年");
        unsure(p, "去年国庆的GMV");
        unsure(new AgentFixture().rules, "国庆期间的GMV");
    }

    @Test
    void attributionTakesAHolidayButNotAKindOfDay() {
        String id = F.agent.createSession(SAM, "holiday").id();
        F.agent.ask(id, "为什么国庆期间GMV下滑了", SAM);
        assertThat(F.events.after(id, 0))
                .extracting(e -> e.type())
                .contains("plan_proposed")
                .doesNotContain("error");
        String other = F.agent.createSession(SAM, "workday").id();
        F.agent.ask(other, "为什么上个月工作日GMV下滑了", SAM);
        assertThat(F.events.after(other, 0))
                .extracting(e -> e.type())
                .doesNotContain("plan_proposed");
    }
}

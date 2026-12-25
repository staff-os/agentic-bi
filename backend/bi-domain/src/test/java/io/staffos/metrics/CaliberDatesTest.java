package io.staffos.metrics;

import static io.staffos.metrics.MetricFixture.ADA;
import static io.staffos.metrics.MetricFixture.SAM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.metrics.MetricViews.CaliberVersion;
import io.staffos.query.compile.CaliberTimeline;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** 口径生效日期：从编辑、评审到取数提示。今天是 2026-12-15。 */
class CaliberDatesTest {
    private static final LocalDate TODAY = MetricFixture.ANCHOR;
    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);

    private final MetricFixture f = new MetricFixture();

    /** 剔除一个渠道的 GMV，渠道不同则计算方式不同。 */
    private static Definition without(String channel, @Nullable LocalDate from) {
        return new Definition(
                new Aggregation(AggFunction.SUM, "pay_amount"),
                null,
                null,
                List.of(
                        new FieldFilter("is_test_account", "eq", List.of(0)),
                        new FieldFilter("channel", "ne", List.of(channel))),
                "dt",
                Additivity.ADDITIVE,
                null,
                from);
    }

    private CaliberChange approve(Definition d) {
        int version = f.service.create(SAM, "gmv", d, "渠道单独核算").version();
        f.service.submit(SAM, "gmv", version, null);
        return f.service.approve(ADA, "gmv", version, null);
    }

    private QueryResult gmv(LocalDate start, LocalDate end, String... compares) {
        return f.queries.execute(
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of("gmv")),
                        List.of(),
                        List.of(),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeSpec.TimeRange.absolute(start, end),
                                List.of(compares),
                                null,
                                null),
                        List.of(),
                        100,
                        null),
                ADA);
    }

    private static List<String> notices(QueryResult r) {
        return r.warnings().stream().filter(w -> w.contains("口径切换日")).toList();
    }

    private List<String> applies(MetricService service) {
        return service.read().detail(SAM, "gmv").versions().stream()
                .map(CaliberVersion::applies)
                .toList();
    }

    @Test
    void aQueryAcrossTheDateIsTaggedAndItsNumbersFollowTheCurrentCaliber() {
        approve(without("直播", DEC_1));

        QueryResult across = gmv(DEC_1.minusDays(3), DEC_1.plusDays(3));
        assertThat(notices(across))
                .singleElement()
                .asString()
                .contains("2026-12-01", "gmv@v2 → gmv@v3", "统一按 gmv@v3 计算");
        assertThat(notices(gmv(DEC_1, DEC_1.plusDays(3)))).isEmpty();
        assertThat(notices(gmv(DEC_1.minusDays(5), DEC_1.minusDays(1)))).isEmpty();

        // 提示不改变取数：切换日之前的日期仍按当前口径计算。
        double whole = total(across);
        double before = total(gmv(DEC_1.minusDays(3), DEC_1.minusDays(1)));
        double after = total(gmv(DEC_1, DEC_1.plusDays(3)));
        assertThat(whole).isEqualTo(before + after, org.assertj.core.data.Offset.offset(0.01));
        assertThat(across.sql()).doesNotContain("UNION");
    }

    private static double total(QueryResult r) {
        return ((Number) r.rows().get(0).get("gmv")).doubleValue();
    }

    @Test
    void aComparisonWithThePeriodBeforeTheDateIsTagged() {
        approve(without("直播", DEC_1));
        QueryResult r = gmv(DEC_1, DEC_1.plusDays(6), "wow");
        assertThat(notices(r)).hasSize(1);
        assertThat(notices(gmv(DEC_1.plusDays(7), DEC_1.plusDays(13), "wow"))).isEmpty();
    }

    @Test
    void withoutADateTheDayOfApprovalIsUsed() {
        CaliberChange c = approve(without("直播", null));
        assertThat(c.definition().effectiveFrom()).isEqualTo(TODAY);
        assertThat(c.replaces()).isEqualTo("gmv@v2");
        assertThat(f.notices.getLast().after()).contains("口径生效日期 2026-12-15");
        assertThat(notices(gmv(TODAY.minusDays(7), TODAY.minusDays(1)))).isEmpty();
        assertThat(notices(gmv(TODAY.minusDays(1), TODAY))).hasSize(1);
    }

    @Test
    void theFirstVersionAppliesToEveryDate() {
        f.service.createComposite(
                SAM,
                new MetricService.NewComposite(
                        "aov",
                        "客单价",
                        List.of(),
                        "每笔订单的平均支付金额",
                        "元",
                        "currency",
                        io.staffos.semantic.model.Enums.Polarity.HIGHER_BETTER,
                        "gmv / order_cnt",
                        "经营周报需要客单价"),
                null);
        CaliberChange c = f.service.approve(ADA, "aov", 1, null);
        assertThat(c.definition().effectiveFrom()).isNull();
        assertThat(f.service.read().detail(SAM, "aov").versions())
                .extracting(CaliberVersion::applies)
                .containsExactly("全部日期");
    }

    @Test
    void aFutureDateCannotBeApprovedYet() {
        int version =
                f.service.create(SAM, "gmv", without("直播", TODAY.plusDays(1)), "下月起单独核算").version();
        f.service.submit(SAM, "gmv", version, null);
        assertThatThrownBy(() -> f.service.approve(ADA, "gmv", version, null))
                .hasMessageContaining("还没有到")
                .hasMessageContaining("计划生效时间");
        assertThat(f.semantics.current().metric("gmv").orElseThrow().defaultCaliber())
                .isEqualTo("gmv@v2");
        assertThat(f.store.change("gmv@v3").orElseThrow().status())
                .isEqualTo(CaliberChange.Status.REVIEW);
    }

    @Test
    void correctingOnlyTheDateMovesTheNotice() {
        approve(without("直播", DEC_1));
        // 同样的计算方式、同样的日期没有变化，不能提交。
        int same = f.service.create(SAM, "gmv", without("直播", DEC_1), "没有变化").version();
        assertThatThrownBy(() -> f.service.submit(SAM, "gmv", same, null))
                .hasMessageContaining("没有变化");
        f.service.delete(SAM, "gmv", same);

        LocalDate corrected = LocalDate.of(2026, 12, 5);
        approve(without("直播", corrected));
        assertThat(notices(gmv(DEC_1.minusDays(2), DEC_1.plusDays(1)))).isEmpty();
        assertThat(notices(gmv(DEC_1, corrected)))
                .singleElement()
                .asString()
                .contains("2026-12-05", "gmv@v2 → gmv@v4")
                .doesNotContain("gmv@v3");
        assertThat(applies(f.service).get(2)).isEqualTo("不再适用");
    }

    @Test
    void rollingBackRemovesTheDateFromTheTimeline() {
        approve(without("直播", DEC_1));
        approve(without("搜索", LocalDate.of(2026, 12, 8)));
        assertThat(applies(f.service).subList(1, 4))
                .containsExactly(
                        "至 2026-11-30（未记录开始日期）", "2026-12-01 至 2026-12-07", "2026-12-08 起");
        assertThat(notices(gmv(DEC_1.minusDays(1), TODAY.minusDays(1))).getFirst())
                .contains("gmv@v2 → gmv@v3 → gmv@v4");

        f.service.rollback(SAM, "gmv", "搜索仍需计入");
        assertThat(notices(gmv(DEC_1, TODAY.minusDays(1)))).isEmpty();
        assertThat(notices(gmv(DEC_1.minusDays(1), DEC_1)))
                .singleElement()
                .asString()
                .contains("gmv@v2 → gmv@v3", "统一按 gmv@v3 计算");
        assertThat(applies(f.service).subList(2, 4)).containsExactly("2026-12-01 起", "不再适用");

        // 回滚后再发布的版本接在回滚后的口径之后，不接在被回滚的版本之后。
        approve(without("推荐", LocalDate.of(2026, 12, 10)));
        assertThat(CaliberTimeline.timeline(f.semantics.current(), "gmv"))
                .extracting(CaliberTimeline.CaliberSegment::caliberId)
                .containsExactly("gmv@v2", "gmv@v3", "gmv@v5");
    }

    @Test
    void theTimelineIsTheSameAfterARestart() {
        approve(without("直播", DEC_1));
        approve(without("搜索", null));
        f.service.rollback(SAM, "gmv", "搜索仍需计入");
        approve(without("推荐", LocalDate.of(2026, 12, 10)));
        var before = CaliberTimeline.timeline(f.semantics.current(), "gmv");

        var fresh = new InMemorySemanticRepository(DemoModel.load(MetricFixture.ANCHOR));
        MetricService restarted = f.restarted(fresh);
        restarted.restore();
        assertThat(CaliberTimeline.timeline(fresh.current(), "gmv")).isEqualTo(before);
        assertThat(applies(restarted)).isEqualTo(applies(f.service));
    }

    /** 升级前批准的版本没有日期，也没有记录被替换的版本：不提示，也不猜测日期。 */
    @Test
    void versionsApprovedBeforeTheUpgradeHaveNoDateAndGiveNoNotice() {
        approve(without("直播", DEC_1));
        CaliberChange c = f.store.change("gmv@v3").orElseThrow();
        f.store.insert(
                new CaliberChange(
                        c.caliberId(),
                        c.metric(),
                        c.version(),
                        c.dataset(),
                        c.definition().from(null),
                        c.reason(),
                        c.status(),
                        c.proposedBy(),
                        c.proposedAt(),
                        c.submittedAt(),
                        c.reviewedBy(),
                        c.reviewedAt(),
                        c.reviewComment(),
                        c.replay(),
                        c.updatedAt(),
                        c.tenant(),
                        null));
        var fresh = new InMemorySemanticRepository(DemoModel.load(MetricFixture.ANCHOR));
        MetricService restarted = f.restarted(fresh);
        restarted.restore();
        assertThat(CaliberTimeline.timeline(fresh.current(), "gmv"))
                .singleElement()
                .satisfies(s -> assertThat(s.effectiveFrom()).isNull());
        assertThat(applies(restarted).getLast()).isEqualTo("未记录生效日期");
    }
}

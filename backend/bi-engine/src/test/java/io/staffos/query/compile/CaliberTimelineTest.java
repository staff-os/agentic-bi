package io.staffos.query.compile;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class CaliberTimelineTest {

    @Test
    void detectsCaliberSwitchBoundaryAndProducesChineseNotice() {
        SemanticModel base = DemoModel.load(LocalDate.of(2026, 12, 15));
        Metric gmv = base.metric("gmv").orElseThrow();
        MetricCaliber current = base.caliber(gmv.defaultCaliber()).orElseThrow();

        MetricCaliber v1 =
                new MetricCaliber(
                        "gmv@v1",
                        "gmv",
                        1,
                        current.dataset(),
                        current.aggregation(),
                        null,
                        null,
                        current.filters(),
                        current.timeField(),
                        current.additivity(),
                        "旧口径（含取消单）",
                        LocalDate.of(2026, 1, 1),
                        LocalDate.of(2026, 5, 31),
                        CaliberStatus.RETIRED,
                        "sam",
                        null,
                        null,
                        null,
                        null);
        MetricCaliber v2 =
                new MetricCaliber(
                        "gmv@v2",
                        "gmv",
                        2,
                        current.dataset(),
                        current.aggregation(),
                        null,
                        null,
                        current.filters(),
                        current.timeField(),
                        current.additivity(),
                        "新口径（剔除取消单）",
                        LocalDate.of(2026, 6, 1),
                        null,
                        CaliberStatus.ACTIVE,
                        "ada",
                        null,
                        null,
                        null,
                        null);
        SemanticModel model = base.toBuilder().putCaliber(v1).putCaliber(v2).build();

        var crossed =
                CaliberTimeline.analyze(
                        model, "gmv", LocalDate.of(2026, 5, 1), LocalDate.of(2026, 7, 1));
        assertThat(crossed.crossedSwitchBoundary()).isTrue();
        assertThat(crossed.segments()).hasSize(2);
        assertThat(crossed.notice()).contains("2026-06-01").contains("gmv@v1 → gmv@v2");

        var single =
                CaliberTimeline.analyze(
                        model, "gmv", LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31));
        assertThat(single.crossedSwitchBoundary()).isFalse();
        assertThat(single.notice()).isEmpty();
    }

    private static final LocalDate JUNE = LocalDate.of(2026, 6, 1);
    private static final LocalDate SEPTEMBER = LocalDate.of(2026, 9, 1);

    private static MetricCaliber version(
            int version, @Nullable LocalDate from, @Nullable String replaces, String field) {
        MetricCaliber base =
                DemoModel.load(LocalDate.of(2026, 12, 15)).caliber("gmv@v1").orElseThrow();
        return new MetricCaliber(
                        "gmv@v" + version,
                        "gmv",
                        version,
                        base.dataset(),
                        new Aggregation(AggFunction.SUM, field),
                        null,
                        null,
                        List.of(),
                        base.timeField(),
                        base.additivity(),
                        "",
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        "ada",
                        null,
                        null,
                        null,
                        null)
                .effective(from, replaces);
    }

    private static SemanticModel model(String current, MetricCaliber... versions) {
        SemanticModel m = DemoModel.load(LocalDate.of(2026, 12, 15));
        var b = m.toBuilder().putMetric(m.metric("gmv").orElseThrow().withDefaultCaliber(current));
        for (MetricCaliber c : versions) {
            b.putCaliber(c);
        }
        return b.build();
    }

    private static List<String> chain(SemanticModel m) {
        return CaliberTimeline.timeline(m, "gmv").stream()
                .map(s -> s.caliberId() + " " + s.effectiveFrom() + "~" + s.effectiveTo())
                .toList();
    }

    /** 平台中批准的版本只记录自己的首日，前一版的末日由此推算，没有日期的首个版本适用于之前的全部日期。 */
    @Test
    void anUndatedFirstVersionEndsWhereTheNextBegins() {
        SemanticModel m =
                model(
                        "gmv@v3",
                        version(1, null, null, "a"),
                        version(2, JUNE, "gmv@v1", "b"),
                        version(3, SEPTEMBER, "gmv@v2", "c"));
        assertThat(chain(m))
                .containsExactly(
                        "gmv@v1 null~2026-05-31",
                        "gmv@v2 2026-06-01~2026-08-31",
                        "gmv@v3 2026-09-01~null");
        var all = CaliberTimeline.analyze(m, "gmv", LocalDate.of(2026, 5, 1), SEPTEMBER);
        assertThat(all.notice())
                .contains("2026-06-01、2026-09-01")
                .contains("gmv@v1 → gmv@v2 → gmv@v3")
                .contains("统一按 gmv@v3 计算");
        // 边界：前一天不跨期，当天开始跨期。
        assertThat(
                        CaliberTimeline.analyze(
                                        m, "gmv", LocalDate.of(2026, 5, 1), JUNE.minusDays(1))
                                .crossedSwitchBoundary())
                .isFalse();
        assertThat(
                        CaliberTimeline.analyze(m, "gmv", LocalDate.of(2026, 5, 1), JUNE)
                                .crossedSwitchBoundary())
                .isTrue();
        assertThat(CaliberTimeline.analyze(m, "gmv", JUNE, JUNE).crossedSwitchBoundary()).isFalse();
    }

    /** 回滚后从当前口径重新追溯。之后批准的新版本接在回滚到的版本后面，中间被回滚的版本不出现。 */
    @Test
    void versionsRolledBackLeaveTheTimeline() {
        MetricCaliber v1 = version(1, null, null, "a");
        MetricCaliber v2 = version(2, JUNE, "gmv@v1", "b");
        assertThat(chain(model("gmv@v1", v1, v2))).containsExactly("gmv@v1 null~null");
        MetricCaliber v3 = version(3, SEPTEMBER, "gmv@v1", "c");
        assertThat(chain(model("gmv@v3", v1, v2, v3)))
                .containsExactly("gmv@v1 null~2026-08-31", "gmv@v3 2026-09-01~null");
    }

    @Test
    void aVersionThatStartsEarlierReplacesTheOneBeforeIt() {
        MetricCaliber v1 = version(1, SEPTEMBER, null, "a");
        MetricCaliber v2 = version(2, SEPTEMBER, "gmv@v1", "b");
        // v3 从更早的日期起适用，v2 被完全取代；首个版本即使日期较晚，也是此前唯一的口径。
        MetricCaliber v3 = version(3, JUNE, "gmv@v2", "c");
        assertThat(chain(model("gmv@v3", v1, v2, v3)))
                .containsExactly("gmv@v1 null~2026-05-31", "gmv@v3 2026-06-01~null");
        // 只改日期、计算方式不变时，视为更正前一版的日期。
        MetricCaliber corrected = version(3, SEPTEMBER, "gmv@v2", "b");
        assertThat(chain(model("gmv@v3", v1, version(2, JUNE, "gmv@v1", "b"), corrected)))
                .containsExactly("gmv@v1 null~2026-08-31", "gmv@v3 2026-09-01~null");
    }

    /** 升级前批准的版本没有日期，不知道从哪天开始适用，不能据此提示。 */
    @Test
    void versionsWithoutADateGiveNoNotice() {
        MetricCaliber v1 = version(1, null, null, "a");
        MetricCaliber v2 = version(2, null, null, "b");
        SemanticModel old = model("gmv@v2", v1, v2);
        assertThat(chain(old)).containsExactly("gmv@v2 null~null");
        assertThat(
                        CaliberTimeline.analyze(old, "gmv", LocalDate.of(2020, 1, 1), SEPTEMBER)
                                .notice())
                .isEmpty();
        assertThat(chain(model("gmv@v3", v1, v2, version(3, JUNE, "gmv@v2", "c"))))
                .containsExactly("gmv@v2 null~2026-05-31", "gmv@v3 2026-06-01~null");
    }

    /** 对比期和本期各在切换日一侧，本期自身不跨期，也要提示。 */
    @Test
    void aComparisonAcrossTheSwitchIsNoticedAndUsesOneCaliber() {
        SemanticModel m =
                model(
                        "gmv@v2",
                        version(1, null, null, "pay_amount"),
                        version(2, LocalDate.of(2026, 12, 7), "gmv@v1", "order_cnt"));
        var compiler =
                new SemanticCompiler(
                        new PermissionEngine(),
                        new TimeResolver(
                                Clock.fixed(
                                        Instant.parse("2026-12-15T02:00:00Z"),
                                        ZoneId.of("Asia/Shanghai")),
                                ZoneId.of("Asia/Shanghai"),
                                1));
        var limits = new SemanticCompiler.Limits(1000, 10000);
        String lastWeek =
                "{\"version\":\"semq/v1\",\"metrics\":[%s],"
                        + "\"time\":{\"range\":{\"relative\":\"last_week\"}%s}}";
        var parser = new QueryParser();
        var root = DemoModel.admin("root");
        assertThat(
                        compiler.compile(
                                        parser.parse(lastWeek.formatted("\"gmv\"", "")),
                                        m,
                                        root,
                                        limits)
                                .warnings())
                .noneMatch(w -> w.contains("口径切换日"));
        var compared =
                compiler.compile(
                        parser.parse(lastWeek.formatted("\"gmv\"", ",\"compare\":[\"wow\"]")),
                        m,
                        root,
                        limits);
        assertThat(compared.warnings())
                .filteredOn(w -> w.contains("口径切换日 2026-12-07"))
                .singleElement()
                .asString()
                .contains("统一按 gmv@v2 计算");
        assertThat(compared.calibers()).containsExactly("gmv@v2");
        var explicit =
                compiler.compile(
                        parser.parse(
                                lastWeek.formatted(
                                        "{\"metric\":\"gmv\",\"caliber\":\"gmv@v1\"}",
                                        ",\"compare\":[\"wow\"]")),
                        m,
                        root,
                        limits);
        assertThat(explicit.warnings()).anyMatch(w -> w.contains("统一按 gmv@v1 计算"));
    }
}

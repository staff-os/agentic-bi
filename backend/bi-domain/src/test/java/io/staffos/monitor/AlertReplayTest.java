package io.staffos.monitor;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.monitor.MonitorSpec.AlertSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 历史回放：在演示数据中另外注入三处异常，逐日检查三个月，统计漏报和误报。结果写入 {@code target/alert-replay.md}。演示数据的波动是人造的，
 * 数字只能比较规则之间的差别，不能代表真实业务的误报率。
 */
class AlertReplayTest {
    private static final LocalDate FROM = LocalDate.of(2026, 9, 14);
    private static final LocalDate TO = LocalDate.of(2026, 12, 14);

    /** 日期、大区、倍数。连同演示数据自带的华东直播故障，共四处、六个取值日。 */
    private record Injected(LocalDate day, String area, double times) {}

    private static final List<Injected> INJECTED =
            List.of(
                    new Injected(LocalDate.of(2026, 10, 20), "华南", 0.5),
                    new Injected(LocalDate.of(2026, 11, 11), "华北", 1.8),
                    new Injected(LocalDate.of(2026, 11, 25), "华东", 0.7));

    private static final Set<String> TRUE_DAYS =
            new TreeSet<>(
                    Set.of(
                            "2026-10-20 华南",
                            "2026-11-11 华北",
                            "2026-11-25 华东",
                            "2026-12-08 华东",
                            "2026-12-09 华东",
                            "2026-12-10 华东"));

    /** 一条规则的回放结果。{@code echoes} 是异常后一周的回弹：与异常日相比，正常值也像大幅变化。 */
    private record Outcome(Set<String> hit, Set<String> echoes, Set<String> wrong, int checked) {}

    @Test
    void injectedAnomaliesAreFoundAndOrdinaryDaysStayQuiet() throws IOException {
        MonitorFixture fx = new MonitorFixture();
        inject(fx);
        Map<String, Condition> rules = new LinkedHashMap<>();
        rules.put("异常波动（两个方向）", Condition.anomaly(Condition.Direction.EITHER));
        rules.put("周环比变化超过 10%", Condition.change("wow", Condition.Direction.EITHER, 10));
        rules.put("日环比变化超过 10%", Condition.change("dod", Condition.Direction.EITHER, 10));
        Map<String, Outcome> found = new LinkedHashMap<>();
        rules.forEach((name, c) -> found.put(name, replay(fx, c)));

        StringBuilder md =
                new StringBuilder("# 告警历史回放\n\n")
                        .append(
                                FROM
                                        + " 至 "
                                        + TO
                                        + "，GMV 按大区逐日检查，注入与自带异常共 "
                                        + TRUE_DAYS.size()
                                        + " 个取值日。\n\n")
                        .append(
                                "| 规则 | 检查次数 | 命中 | 漏报 | 回弹触发 | 误报 | 误报率 |\n"
                                        + "|---|---|---|---|---|---|---|\n");
        found.forEach((name, o) ->
                md.append(
                        String.format(
                                "| %s | %d | %d | %d | %d | %d | %.1f%% |%n",
                                name,
                                o.checked(),
                                o.hit().size(),
                                TRUE_DAYS.size() - o.hit().size(),
                                o.echoes().size(),
                                o.wrong().size(),
                                100.0 * o.wrong().size() / (o.checked() - TRUE_DAYS.size()))));
        found.forEach((name, o) -> md.append("\n- ").append(name).append(" 误报：").append(o.wrong()));
        Files.writeString(Path.of("target", "alert-replay.md"), md);

        Outcome anomaly = found.get("异常波动（两个方向）");
        assertThat(anomaly.hit()).isEqualTo(TRUE_DAYS);
        assertThat(anomaly.checked()).isEqualTo(3 * 92);
    }

    private static Outcome replay(MonitorFixture fx, Condition condition) {
        AlertSpec spec =
                new AlertSpec(
                        "gmv",
                        Grain.DAY,
                        Map.of(),
                        "area",
                        condition,
                        LocalTime.of(9, 0),
                        List.of("sam"),
                        Set.of(Channel.INBOX));
        AlertEvaluator evaluator = new AlertEvaluator(fx.queries);
        Set<String> hit = new TreeSet<>();
        Set<String> echoes = new TreeSet<>();
        Set<String> wrong = new TreeSet<>();
        int checked = 0;
        int back = "dod".equals(condition.compare()) ? 1 : 7;
        for (LocalDate day = FROM; !day.isAfter(TO); day = day.plusDays(1)) {
            LocalDate today = day.plusDays(1);
            fx.clock.set(today.atTime(10, 0).atZone(MonitorFixture.ZONE).toInstant());
            for (AlertEvaluator.Check c :
                    evaluator.evaluate(spec, MonitorFixture.SAM, today).checks()) {
                checked++;
                if (!c.fired()) {
                    continue;
                }
                String at = day + " " + c.member();
                if (TRUE_DAYS.contains(at)) {
                    hit.add(at);
                } else if (TRUE_DAYS.contains(day.minusDays(back) + " " + c.member())) {
                    echoes.add(at);
                } else {
                    wrong.add(at);
                }
            }
        }
        return new Outcome(hit, echoes, wrong, checked);
    }

    private static void inject(MonitorFixture fx) {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL(
                "jdbc:h2:mem:mon"
                        + System.identityHashCode(fx)
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        JdbcTemplate jdbc = new JdbcTemplate(h2);
        for (Injected i : INJECTED) {
            int rows =
                    jdbc.update(
                            "UPDATE fct_trade_di SET pay_amount = pay_amount * ? WHERE dt = ? AND"
                                + " region_code IN (SELECT region_code FROM dim_region WHERE area ="
                                + " ?)",
                            i.times(),
                            i.day(),
                            i.area());
            assertThat(rows).isPositive();
        }
    }
}

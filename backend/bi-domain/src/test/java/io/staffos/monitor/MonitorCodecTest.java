package io.staffos.monitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.monitor.MonitorRun.RecipientResult;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.monitor.MonitorSpec.SubscriptionSpec;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class MonitorCodecTest {
    private final MonitorFixture fx = new MonitorFixture();
    private final MonitorCodec codec = new MonitorCodec(fx.dashboardCodec);

    private static String q(String s) {
        return s.replace('\'', '"');
    }

    @Test
    void subscriptionsRoundTrip() {
        String json =
                q(
                        "{'type':'subscription','dashboard':'db1','widgets':['w1'],"
                            + "'filters':{'time':{'relative':'last_week'},'dimensions':{'channel':['直播']}},"
                            + "'cadence':{'every':'week','days':['mon','fri'],'time':'09:30'},"
                            + "'recipients':['alice','bob','alice'],'channels':['inbox','email'],'skipEmpty':false}");
        SubscriptionSpec s = (SubscriptionSpec) codec.read(json);
        assertThat(s.cadence().days()).containsExactly(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);
        assertThat(s.cadence().cron()).isEqualTo("0 30 9 * * MON,FRI");
        assertThat(s.cadence().label()).isEqualTo("每周一、五 09:30");
        assertThat(s.recipients()).containsExactly("alice", "bob");
        assertThat(s.filters().dimensions()).containsEntry("channel", List.of("直播"));
        assertThat(s.skipEmpty()).isFalse();
        assertThat(codec.read(codec.write(s))).isEqualTo(s);
    }

    @Test
    void alertsRoundTrip() {
        String change =
                q(
                        "{'type':'alert','metric':'gmv','grain':'week','where':{'channel':['直播']},"
                            + "'splitBy':'area','condition':{'kind':'change','compare':'wow',"
                            + "'direction':'down','percent':10},'time':'09:00','recipients':['alice'],"
                            + "'channels':['inbox']}");
        AlertSpec a = (AlertSpec) codec.read(change);
        assertThat(a.cadence().cron()).isEqualTo("0 0 9 * * MON");
        assertThat(a.conditions().label(String::valueOf)).isEqualTo("周环比下降超过 10%");
        assertThat(codec.read(codec.write(a))).isEqualTo(a);

        String threshold =
                q(
                        "{'type':'alert','metric':'gmv','grain':'month','condition':{'kind':'threshold',"
                            + "'op':'>=','value':5},'time':'07:15','recipients':['alice'],'channels':['email']}");
        AlertSpec t = (AlertSpec) codec.read(threshold);
        assertThat(t.splitBy()).isNull();
        assertThat(t.cadence().cron()).isEqualTo("0 15 7 1 * *");
        assertThat(codec.read(codec.write(t))).isEqualTo(t);
    }

    @Test
    void requestsCarryANameAndASpec() {
        String body =
                q(
                        "{'name':' 日报 ','spec':{'type':'subscription','dashboard':'d',"
                            + "'cadence':{'every':'day','time':'09:00'},'recipients':['a'],'channels':['inbox']}}");
        MonitorCodec.Named n = codec.named(body);
        assertThat(n.name()).isEqualTo("日报");
        assertThat(n.spec()).isInstanceOf(SubscriptionSpec.class);
        assertThat(codec.named(q("{'spec':" + q(codec.write(n.spec())) + "}")).name()).isEmpty();
        assertThatThrownBy(() -> codec.named(q("{'name':'x'}"))).hasMessage("缺少 spec");
        assertThatThrownBy(() -> codec.named(q("{'name':'x','spec':{},'more':1}")))
                .hasMessage("不认识的字段：more");
        assertThatThrownBy(() -> codec.named("[]")).hasMessage("需要一个对象");
    }

    @Test
    void dailyAndMonthlyCadences() {
        String daily =
                q(
                        "{'type':'subscription','dashboard':'d','cadence':{'every':'day','time':'18:05'},"
                            + "'recipients':['a'],'channels':['inbox']}");
        SubscriptionSpec s = (SubscriptionSpec) codec.read(daily);
        assertThat(s.cadence().cron()).isEqualTo("0 5 18 * * *");
        assertThat(s.skipEmpty()).isTrue();
        assertThat(s.widgets()).isEmpty();
        String monthly =
                q(
                        "{'type':'subscription','dashboard':'d','cadence':{'every':'month','day':28,"
                            + "'time':'06:00'},'recipients':['a'],'channels':['inbox']}");
        assertThat(((SubscriptionSpec) codec.read(monthly)).cadence().label())
                .isEqualTo("每月 28 日 06:00");
    }

    @Test
    void badInputSaysWhichField() {
        assertThatThrownBy(() -> codec.read("nope")).hasMessage("请求不是合法的 JSON");
        assertThatThrownBy(() -> codec.read("[]")).hasMessage("需要一个对象");
        assertThatThrownBy(() -> codec.read(q("{'type':'x'}"))).hasMessage("未知类型：x");
        assertThatThrownBy(() -> codec.read(q("{'type':'subscription','extra':1}")))
                .hasMessage("不认识的字段：extra");
        assertThatThrownBy(() -> codec.read(q("{'type':'subscription','dashboard':'d'}")))
                .hasMessage("缺少推送周期");
        String base =
                "{'type':'subscription','dashboard':'d','recipients':['a'],'channels':['inbox'],";
        assertThatThrownBy(() -> codec.read(q(base + "'cadence':{'every':'hour','time':'09:00'}}")))
                .hasMessage("推送周期只能是 day、week 或 month");
        assertThatThrownBy(() ->
                        codec.read(
                                q(
                                        base
                                                + "'cadence':{'every':'week','days':['xyz'],'time':'09:00'}}")))
                .hasMessage("不认识的星期：xyz");
        assertThatThrownBy(
                        () -> codec.read(q(base + "'cadence':{'every':'month','time':'09:00'}}")))
                .hasMessage("每月推送需要指定日期");
        assertThatThrownBy(() -> codec.read(q(base + "'cadence':{'every':'day','time':'9点'}}")))
                .hasMessage("时刻格式应为 HH:mm");
        assertThatThrownBy(() ->
                        codec.read(
                                q(
                                        "{'type':'subscription','dashboard':'d','recipients':['a'],"
                                            + "'channels':['sms'],'cadence':{'every':'day','time':'09:00'}}")))
                .hasMessage("不支持的渠道：sms");
        assertThatThrownBy(() ->
                        codec.read(
                                q(
                                        "{'type':'subscription','dashboard':'d','recipients':[1],"
                                            + "'channels':['inbox'],'cadence':{'every':'day','time':'09:00'}}")))
                .hasMessage("需要一个字符串数组");
        String alert = "{'type':'alert','metric':'gmv','time':'09:00','recipients':['a'],";
        assertThatThrownBy(() -> codec.read(q(alert + "'grain':'year'}")))
                .hasMessage("检查周期只能是 day、week 或 month");
        assertThatThrownBy(() -> codec.read(q(alert + "'grain':'day'}"))).hasMessage("缺少告警条件");
        assertThatThrownBy(() ->
                        codec.read(q(alert + "'grain':'day','condition':{'kind':'between'}}")))
                .hasMessage("条件只能是 threshold、change 或 anomaly");
        assertThatThrownBy(() ->
                        codec.read(
                                q(
                                        alert
                                                + "'grain':'day','condition':{'kind':'threshold','op':'<','value':'x'}}")))
                .hasMessage("阈值需要是数字");
        assertThatThrownBy(() ->
                        codec.read(
                                q(
                                        alert
                                                + "'grain':'day','condition':{'kind':'change','compare':'dod'}}")))
                .hasMessage("变化幅度需要是数字");
        assertThatThrownBy(() ->
                        codec.read(
                                q(
                                        alert
                                                + "'grain':'day','condition':{'kind':'change','compare':'dod',"
                                                + "'percent':5,'direction':'sideways'}}")))
                .hasMessage("方向只能是 down、up 或 either");
        assertThatThrownBy(() -> codec.read(q(alert + "'grain':'day','where':[]}")))
                .hasMessage("需要一个对象");
    }

    @Test
    void bodiesAndRunResultsRoundTrip() {
        MessageBody body =
                new MessageBody(
                        List.of(
                                MessageBody.MessageBlock.kpi("GMV", "¥1万"),
                                MessageBody.MessageBlock.table(
                                        "各大区", List.of("大区", "GMV"), List.of(List.of("华东", "1"))),
                                MessageBody.MessageBlock.note("库存", "无权")),
                        List.of(new MessageBody.MessageAction("ask", "分析原因", "为什么")));
        assertThat(codec.readBody(codec.writeBody(body))).isEqualTo(body);
        assertThat(body.plain()).contains("GMV：¥1万").contains("各大区\n  大区 | GMV\n  华东 | 1");
        List<RecipientResult> results =
                List.of(
                        new RecipientResult("a", MonitorRun.Status.SENT, null),
                        new RecipientResult("b", MonitorRun.Status.SKIPPED, "无邮箱"));
        assertThat(codec.readResults(codec.writeResults(results))).isEqualTo(results);
    }

    @Test
    void cadenceAndConditionRules() {
        assertThatThrownBy(
                        () -> MonitorRules.cadence(Cadence.weekly(List.of(), LocalTime.of(9, 0))))
                .hasMessage("每周推送至少选择一天");
        assertThatThrownBy(() -> MonitorRules.cadence(Cadence.monthly(31, LocalTime.of(9, 0))))
                .hasMessage("每月推送的日期只能是 1–28 日");
        assertThat(Cadence.daily(LocalTime.of(9, 7, 33)).time()).isEqualTo(LocalTime.of(9, 7));
        Condition up = Condition.change("yoy", Condition.Direction.UP, 10);
        assertThat(up.holds(110.0, 100.0)).isTrue();
        assertThat(up.holds(105.0, 100.0)).isFalse();
        assertThat(up.holds(110.0, 0.0)).isFalse();
        assertThat(up.holds(null, 100.0)).isFalse();
        assertThat(up.label(String::valueOf)).isEqualTo("同比上涨超过 10%");
        Condition either = Condition.change("dod", Condition.Direction.EITHER, 10);
        assertThat(either.holds(80.0, 100.0)).isTrue();
        assertThat(either.label(String::valueOf)).isEqualTo("日环比变化超过 10%");
        assertThat(Condition.threshold(">", 1).holds(2.0, null)).isTrue();
        assertThat(Condition.threshold("<=", 1).holds(1.0, null)).isTrue();
        assertThat(Condition.threshold(">=", 1).label(v -> "1")).isEqualTo("不低于 1");
        assertThat(Condition.threshold("<=", 1).label(v -> "1")).isEqualTo("不高于 1");
        assertThat(Condition.threshold(">", 1).label(v -> "1")).isEqualTo("高于 1");
        assertThat(Condition.compareLabel("mom")).isEqualTo("月环比");
        assertThat(Condition.compareLabel(null)).isEqualTo("对比");
        assertThat(Grain.MONTH.period(java.time.LocalDate.of(2026, 3, 10)))
                .containsExactly(
                        java.time.LocalDate.of(2026, 2, 1), java.time.LocalDate.of(2026, 2, 28));
    }

    @Test
    void valuesFormatLikeTheWebApp() {
        assertThat(Values.money(4_607_400)).isEqualTo("¥460.74万");
        assertThat(Values.money(12.5)).isEqualTo("¥12.50");
        assertThat(Values.number(30_712)).isEqualTo("30,712");
        assertThat(Values.number(0.125)).isEqualTo("0.13");
        assertThat(Values.percent(-0.0964)).isEqualTo("-9.64%");
        assertThat(Values.percent(0.05)).isEqualTo("+5.00%");
    }
}

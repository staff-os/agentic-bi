package io.staffos.monitor;

import static io.staffos.monitor.MonitorFixture.ADMIN;
import static io.staffos.monitor.MonitorFixture.ALICE;
import static io.staffos.monitor.MonitorFixture.BOB;
import static io.staffos.monitor.MonitorFixture.GUEST;
import static io.staffos.monitor.MonitorFixture.SAM;
import static io.staffos.monitor.MonitorFixture.ZONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.directory.UserProfile;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.dashboard.FilterState;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.monitor.MonitorRun.RecipientResult;
import io.staffos.monitor.MonitorRun.Status;
import io.staffos.monitor.MonitorService.ItemView;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.monitor.MonitorSpec.SubscriptionSpec;
import io.staffos.query.QueryLimits;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MonitorServiceTest {
    private final MonitorFixture fx = new MonitorFixture();
    private final MonitorService service = fx.service;

    private static final Cadence MONDAY_NINE =
            Cadence.weekly(List.of(DayOfWeek.MONDAY), LocalTime.of(9, 0));

    private SubscriptionSpec sub(String dashboard, List<String> widgets, String... recipients) {
        return new SubscriptionSpec(
                dashboard,
                widgets,
                FilterState.NONE,
                MONDAY_NINE,
                List.of(recipients),
                Set.of(Channel.INBOX, Channel.EMAIL),
                true);
    }

    private static AlertSpec gmvDropByArea(double percent, String... recipients) {
        return new AlertSpec(
                "gmv",
                Grain.WEEK,
                Map.of(),
                "area",
                Condition.change("wow", Condition.Direction.DOWN, percent),
                LocalTime.of(9, 0),
                List.of(recipients),
                Set.of(Channel.INBOX));
    }

    private List<InboxMessage> inbox(io.staffos.common.Scope s) {
        return fx.inboxService.list(s, null);
    }

    private static String text(InboxMessage m) {
        return m.body().plain();
    }

    // ------------------------------------------------------------------ subscriptions

    @Test
    void eachRecipientGetsTheDigestWithTheirOwnRows() {
        String board = fx.weekly();
        ItemView v = service.create(ALICE, "周报订阅", sub(board, List.of(), "alice", "bob"));
        MonitorRun run = service.runNow(ALICE, v.item().id());

        assertThat(run.status()).isEqualTo(Status.SENT);
        assertThat(run.summary()).isEqualTo("已发送 2 人");
        String alice = text(inbox(ALICE).get(0));
        String bob = text(inbox(BOB).get(0));
        assertThat(alice).contains("华东").doesNotContain("华南");
        assertThat(bob).contains("华南").doesNotContain("华东");
        // The KPI line carries the comparison; the text widget comes along; the supply widget
        // explains.
        assertThat(alice).contains("上周GMV：¥").contains("周环比");
        assertThat(alice).contains("数字按你的数据权限计算");
        assertThat(alice).contains("期末库存：你没有查看这个组件数据的权限");
        assertThat(inbox(ALICE).get(0).title()).isEqualTo("【订阅】周报订阅 · 12-15");
        assertThat(inbox(ALICE).get(0).body().actions())
                .extracting(MessageBody.MessageAction::kind)
                .containsExactly("open_dashboard");
        assertThat(fx.mails)
                .containsExactly(
                        "【订阅】周报订阅 · 12-15 -> [alice@example.com]",
                        "【订阅】周报订阅 · 12-15 -> [bob@example.com]");
    }

    @Test
    void crosstabsKeepTheirLayoutInTheDigest() {
        var r = fx.dashboards.create(SAM, "交叉表", null);
        var query =
                fx.query(
                        "{'metrics':['gmv'],'dimensions':['area','channel'],'time':{'range':{'relative':'last_week'}}}");
        var pivot = new DashboardSpec.Pivot("area", true, false);
        var widget =
                new DashboardSpec.Widget(
                        "w1", "pivot", "大区交叉表", query, null, null, true, true, List.of(), pivot,
                        null, null);
        var saved =
                fx.dashboards.save(
                        SAM,
                        r.id(),
                        r.version(),
                        new DashboardSpec(
                                "交叉表",
                                "",
                                new DashboardSpec.Filters(null, List.of()),
                                List.of(widget)));
        fx.dashboards.publish(SAM, saved.id(), saved.version());
        service.runNow(SAM, service.create(SAM, "交叉订阅", sub(r.id(), List.of(), "sam")).item().id());
        MessageBlock block = inbox(SAM).get(0).body().blocks().getFirst();
        assertThat(block.columns()).startsWith("渠道").contains("华东 · GMV", "合计 · GMV");
        assertThat(block.rows().getLast()).startsWith("合计").doesNotContain("—");
    }

    @Test
    void longTablesAndTrendsAreSummedUpFromAllTheirRows() {
        var r = fx.dashboards.create(SAM, "明细", null);
        String daily =
                "{'metrics':['gmv'],'dimensions':['area','channel'],"
                        + "'time':{'range':{'relative':'last_n_days','n':%d},'grain':'day'}}";
        String trend =
                "{'metrics':['gmv'],'time':{'range':{'relative':'last_n_days','n':30},'grain':'day'}}";
        var saved =
                fx.dashboards.save(
                        SAM,
                        r.id(),
                        r.version(),
                        new DashboardSpec(
                                "明细",
                                "",
                                new DashboardSpec.Filters(null, List.of()),
                                List.of(
                                        fx.widget("week", "table", "一周明细", daily.formatted(7)),
                                        fx.widget("long", "table", "长明细", daily.formatted(60)),
                                        fx.widget("trend", "line", "趋势", trend))));
        fx.dashboards.publish(SAM, saved.id(), saved.version());
        int week = fx.dashboards.data(SAM, r.id(), "week", FilterState.NONE).result().rows().size();
        assertThat(week).isGreaterThan(20);

        service.runNow(SAM, service.create(SAM, "明细订阅", sub(r.id(), List.of(), "sam")).item().id());
        List<MessageBlock> blocks = inbox(SAM).get(0).body().blocks();
        assertThat(blocks)
                .extracting(MessageBlock::title)
                .containsExactly(
                        "一周明细（前 10 行，共 " + week + " 行）", "长明细（前 10 行，超过 200 行）", "趋势（最近 10 个时间点）");
        assertThat(blocks).allMatch(b -> b.rows().size() == 10);
        // 趋势的最后一行是昨天，不是前 20 行里的最后一天。
        assertThat(blocks.get(2).rows().getLast().getFirst()).contains("12-14");
    }

    @Test
    void selectedWidgetsAndFiltersAreApplied() {
        String board = fx.weekly();
        SubscriptionSpec spec =
                new SubscriptionSpec(
                        board,
                        List.of("area"),
                        new FilterState(
                                TimeRange.relative("yesterday", null),
                                Map.of("channel", List.of("直播")),
                                Map.of(),
                                false,
                                false),
                        Cadence.daily(LocalTime.of(8, 30)),
                        List.of("sam"),
                        Set.of(Channel.INBOX),
                        true);
        ItemView v = service.create(SAM, "直播日报", spec);
        assertThat(v.cadence()).isEqualTo("每天 08:30");
        assertThat(v.target()).isEqualTo("经营周报");
        service.runNow(SAM, v.item().id());
        List<MessageBlock> blocks = inbox(SAM).get(0).body().blocks();
        assertThat(blocks).hasSize(1);
        assertThat(blocks.get(0).title()).isEqualTo("各大区GMV");
        assertThat(blocks.get(0).rows()).hasSize(3);
        assertThat(fx.mails).isEmpty();
    }

    @Test
    void recipientsWhoCannotSeeTheDashboardAreRefused() {
        String board = fx.weekly();
        fx.dashboards.setVisibility(
                SAM, board, io.staffos.dashboard.DashboardRecord.Visibility.PRIVATE);
        assertThatThrownBy(() -> service.create(SAM, "周报", sub(board, List.of(), "sam", "bob")))
                .hasMessageContaining("以下收件人无法查看该看板")
                .hasMessageContaining("bob名（bob）");
    }

    @Test
    void invalidSubscriptionsAreRefusedWithTheField() {
        String board = fx.weekly();
        assertThatThrownBy(() -> service.create(ALICE, "x", sub(board, List.of("nope"), "alice")))
                .hasMessageContaining("看板没有这个组件");
        assertThatThrownBy(() -> service.create(ALICE, "x", sub(board, List.of(), "carol")))
                .hasMessageContaining("不在用户目录中")
                .hasMessageContaining("carol");
        assertThatThrownBy(() -> service.create(ALICE, " ", sub(board, List.of(), "alice")))
                .hasMessageContaining("名称不能为空");
        SubscriptionSpec province =
                new SubscriptionSpec(
                        board,
                        List.of(),
                        new FilterState(
                                null, Map.of("province", List.of("上海")), Map.of(), false, false),
                        MONDAY_NINE,
                        List.of("alice"),
                        Set.of(Channel.INBOX),
                        true);
        assertThatThrownBy(() -> service.create(ALICE, "x", province))
                .hasMessageContaining("看板没有「省份」筛选器");
        String draft = fx.dashboards.create(ALICE, "草稿", null).id();
        assertThatThrownBy(() -> service.create(ALICE, "x", sub(draft, List.of(), "alice")))
                .hasMessageContaining("看板尚未发布");
    }

    @Test
    void emptyDigestsAreSkippedWhenAsked() {
        String board = fx.weekly();
        SubscriptionSpec future =
                new SubscriptionSpec(
                        board,
                        List.of("kpi", "area"),
                        new FilterState(
                                TimeRange.absolute(
                                        LocalDate.of(2030, 1, 1), LocalDate.of(2030, 1, 7)),
                                Map.of(),
                                Map.of(),
                                false,
                                false),
                        MONDAY_NINE,
                        List.of("alice"),
                        Set.of(Channel.INBOX),
                        true);
        ItemView v = service.create(ALICE, "未来", future);
        MonitorRun run = service.runNow(ALICE, v.item().id());
        assertThat(run.status()).isEqualTo(Status.SKIPPED);
        assertThat(run.recipients())
                .extracting(RecipientResult::note)
                .containsExactly("所有组件都没有数据，未发送");
        assertThat(inbox(ALICE)).isEmpty();
    }

    @Test
    void recipientsWithoutEmailOrWithOldProfilesAreHandled() {
        String board = fx.weekly();
        SubscriptionSpec mailOnly =
                new SubscriptionSpec(
                        board,
                        List.of(),
                        FilterState.NONE,
                        MONDAY_NINE,
                        List.of("guest", "bob"),
                        Set.of(Channel.EMAIL),
                        false);
        ItemView v = service.create(SAM, "邮件", mailOnly);
        // bob has not signed in for a long time by the time it runs.
        fx.directory.record(
                new UserProfile(
                        BOB,
                        "bob名",
                        "bob@example.com",
                        fx.clock.instant().minus(Duration.ofDays(40))));
        MonitorRun run = service.runNow(SAM, v.item().id());
        assertThat(run.status()).isEqualTo(Status.SKIPPED);
        assertThat(run.recipients())
                .extracting(RecipientResult::note)
                .containsExactly("收件人没有邮箱，未发邮件", "超过 30 天未登录，权限信息已过期");
        assertThat(service.recipients(SAM))
                .extracting(MonitorService.Recipient::user)
                .doesNotContain("bob");
    }

    @Test
    void aDeletedDashboardFailsTheRunAndFiveFailuresPauseIt() {
        String board = fx.weekly();
        ItemView v = service.create(SAM, "周报", sub(board, List.of(), "sam"));
        fx.dashboards.delete(SAM, board);
        for (int i = 0; i < 4; i++) {
            MonitorRun run = service.runNow(SAM, v.item().id());
            assertThat(run.status()).isEqualTo(Status.FAILED);
            assertThat(run.summary()).isEqualTo("看板不存在或创建人已无法查看");
        }
        assertThat(service.get(SAM, v.item().id()).item().enabled()).isTrue();
        service.runNow(SAM, v.item().id());
        MonitorItem paused = service.get(SAM, v.item().id()).item();
        assertThat(paused.enabled()).isFalse();
        assertThat(paused.pausedReason()).startsWith("连续 5 次运行失败");
        InboxMessage notice = inbox(SAM).get(0);
        assertThat(notice.kind()).isEqualTo(InboxMessage.Kind.SYSTEM);
        assertThat(notice.title()).isEqualTo("【系统】周报 已自动暂停");
        // Resuming clears the count.
        assertThat(service.setEnabled(SAM, v.item().id(), true).item().failures()).isZero();
    }

    // ------------------------------------------------------------------ alerts

    @Test
    void anAlertFiresPerRecipientWithTheirOwnRowsAndAsksWhy() {
        ItemView v = service.create(SAM, "GMV 周环比下降", gmvDropByArea(5, "sam", "alice", "bob"));
        assertThat(v.target()).isEqualTo("GMV · 按大区");
        assertThat(v.condition()).isEqualTo("周环比下降超过 5%");
        assertThat(v.cadence()).isEqualTo("每周一 09:00");

        MonitorRun run = service.runNow(SAM, v.item().id());
        assertThat(run.status()).isEqualTo(Status.TRIGGERED);
        assertThat(run.summary()).isEqualTo("触发 2 人");
        assertThat(run.recipients())
                .extracting(RecipientResult::user, RecipientResult::status, RecipientResult::note)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("sam", Status.TRIGGERED, "华东（-9.64%）"),
                        org.assertj.core.groups.Tuple.tuple(
                                "alice", Status.TRIGGERED, "华东（-9.64%）"),
                        org.assertj.core.groups.Tuple.tuple("bob", Status.QUIET, null));

        InboxMessage m = inbox(ALICE).get(0);
        assertThat(m.kind()).isEqualTo(InboxMessage.Kind.ALERT);
        assertThat(m.title()).isEqualTo("【告警】GMV 周环比下降 · 华东");
        assertThat(text(m))
                .contains("上周（12-07 ~ 12-13）华东 GMV")
                .contains("周环比 -9.64%")
                .contains("条件：周环比下降超过 5%");
        assertThat(m.body().actions())
                .extracting(MessageBody.MessageAction::kind, MessageBody.MessageAction::target)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ask", "为什么上周华东GMV下滑了"),
                        org.assertj.core.groups.Tuple.tuple("open_item", v.item().id()));
        assertThat(inbox(BOB)).isEmpty();
    }

    @Test
    void anAlertRemindsOncePerPeriodAndValue() {
        ItemView v = service.create(SAM, "GMV", gmvDropByArea(5, "alice"));
        service.runNow(SAM, v.item().id());
        service.runNow(SAM, v.item().id());
        assertThat(inbox(ALICE)).hasSize(1);
    }

    /** 预览行数可以配置，只看预览会漏掉排在后面的分组。 */
    @Test
    void everyGroupIsJudgedHoweverShortThePreviewIs() {
        Duration timeout = Duration.ofSeconds(30);
        var short1 = new MonitorFixture(new QueryLimits(1000, 10_000, 1, timeout, timeout));
        AlertSpec low =
                new AlertSpec(
                        "gmv",
                        Grain.WEEK,
                        Map.of(),
                        "area",
                        Condition.threshold("<", 1_000_000_000),
                        LocalTime.of(9, 0),
                        List.of("sam"),
                        Set.of(Channel.INBOX));
        ItemView v = short1.service.create(SAM, "GMV 偏低", low);
        assertThat(short1.service.runNow(SAM, v.item().id()).status()).isEqualTo(Status.TRIGGERED);
        assertThat(short1.inboxService.list(SAM, null))
                .extracting(InboxMessage::title)
                .containsExactlyInAnyOrder("【告警】GMV 偏低 · 华东", "【告警】GMV 偏低 · 华南", "【告警】GMV 偏低 · 华北");
    }

    @Test
    void thresholdAlertsAndQuietRuns() {
        AlertSpec low =
                new AlertSpec(
                        "gmv",
                        Grain.DAY,
                        Map.of("channel", List.of("直播")),
                        null,
                        Condition.threshold("<", 1_000_000_000),
                        LocalTime.of(8, 0),
                        List.of("alice"),
                        Set.of(Channel.INBOX));
        ItemView v = service.create(ALICE, "直播 GMV 偏低", low);
        assertThat(v.condition()).isEqualTo("低于 1,000,000,000");
        assertThat(service.runNow(ALICE, v.item().id()).status()).isEqualTo(Status.TRIGGERED);
        InboxMessage m = inbox(ALICE).get(0);
        assertThat(m.title()).isEqualTo("【告警】直播 GMV 偏低");
        assertThat(m.body().actions().get(0).target()).isEqualTo("为什么昨天GMV偏低");
        assertThat(text(m)).contains("昨天（12-14） GMV").contains("条件：低于 ¥100000.00万");

        AlertSpec high =
                new AlertSpec(
                        "gmv",
                        Grain.MONTH,
                        Map.of(),
                        null,
                        Condition.threshold(">=", 1e15),
                        LocalTime.of(8, 0),
                        List.of("alice"),
                        Set.of(Channel.INBOX));
        ItemView q = service.create(ALICE, "不会触发", high);
        assertThat(q.cadence()).isEqualTo("每月 1 日 08:00");
        MonitorRun quiet = service.runNow(ALICE, q.item().id());
        assertThat(quiet.status()).isEqualTo(Status.QUIET);
        assertThat(quiet.summary()).isEqualTo("未触发");
    }

    @Test
    void alertsOnMetricsARecipientMayNotReadSkipThem() {
        AlertSpec stock =
                new AlertSpec(
                        "stock_qty",
                        Grain.WEEK,
                        Map.of(),
                        null,
                        Condition.threshold(">", 0),
                        LocalTime.of(9, 0),
                        List.of("sam", "alice"),
                        Set.of(Channel.INBOX));
        ItemView v = service.create(SAM, "库存", stock);
        MonitorRun run = service.runNow(SAM, v.item().id());
        assertThat(run.recipients())
                .extracting(RecipientResult::status, RecipientResult::note)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                Status.TRIGGERED, "期末库存（" + firstStock(run) + "）"),
                        org.assertj.core.groups.Tuple.tuple(Status.SKIPPED, "无权查看该指标"));
        // alice cannot even create it.
        assertThatThrownBy(() -> service.create(ALICE, "库存", stock))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("告警查询不正确")
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
    }

    private static String firstStock(MonitorRun run) {
        String note = run.recipients().get(0).note();
        return note == null ? "" : note.substring(note.indexOf('（') + 1, note.indexOf('）'));
    }

    @Test
    void invalidAlertsAreRefused() {
        assertThatThrownBy(() -> service.create(SAM, "x", gmvDropByArea(0, "sam")))
                .hasMessageContaining("变化幅度");
        AlertSpec mom =
                new AlertSpec(
                        "gmv",
                        Grain.WEEK,
                        Map.of(),
                        null,
                        Condition.change("mom", Condition.Direction.UP, 10),
                        LocalTime.of(9, 0),
                        List.of("sam"),
                        Set.of(Channel.INBOX));
        assertThatThrownBy(() -> service.create(SAM, "x", mom))
                .hasMessageContaining("上周只能用 周环比、同比 对比");
        AlertSpec unknown =
                new AlertSpec(
                        "nope",
                        Grain.WEEK,
                        Map.of(),
                        null,
                        Condition.threshold(">", 1),
                        LocalTime.of(9, 0),
                        List.of("sam"),
                        Set.of(Channel.INBOX));
        assertThatThrownBy(() -> service.create(SAM, "x", unknown)).hasMessageContaining("指标不存在");
        AlertSpec splitTwice =
                new AlertSpec(
                        "gmv",
                        Grain.WEEK,
                        Map.of("area", List.of("华东")),
                        "area",
                        Condition.threshold(">", 1),
                        LocalTime.of(9, 0),
                        List.of("sam"),
                        Set.of());
        assertThatThrownBy(() -> service.create(SAM, "x", splitTwice))
                .hasMessageContaining("至少选择一个渠道");
    }

    @Test
    void aTrialShowsWhatWouldFireWithoutSending() {
        MonitorService.Trial t = service.tryAlert(ALICE, gmvDropByArea(5, "alice"));
        assertThat(t.period()).isEqualTo("上周（2026-12-07 ~ 2026-12-13）");
        assertThat(t.checks())
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.member()).isEqualTo("华东");
                    assertThat(r.rate()).isEqualTo("-9.64%");
                    assertThat(r.fired()).isTrue();
                });
        assertThat(fx.inbox.messages).isEmpty();
        assertThatThrownBy(() -> service.tryAlert(GUEST, gmvDropByArea(5, "guest")))
                .hasMessageContaining("查看者不能新建");
    }

    // ------------------------------------------------------------------ access and lifecycle

    @Test
    void onlyCreatorsAndAdminsSeeAndChangeItems() {
        ItemView v = service.create(ALICE, "GMV", gmvDropByArea(5, "alice", "bob"));
        String id = v.item().id();
        assertThat(service.list(ALICE, null)).hasSize(1);
        assertThat(service.list(BOB, null)).isEmpty();
        assertThat(service.list(ADMIN, MonitorItem.Kind.ALERT)).hasSize(1);
        assertThat(service.list(ADMIN, MonitorItem.Kind.SUBSCRIPTION)).isEmpty();
        assertThatThrownBy(() -> service.runNow(BOB, id)).hasMessage("订阅或告警不存在");
        assertThatThrownBy(() -> service.create(GUEST, "x", gmvDropByArea(5, "guest")))
                .hasMessageContaining("查看者不能新建");

        ItemView changed =
                service.update(ALICE, id, v.item().version(), "GMV 下滑", gmvDropByArea(8, "alice"));
        assertThat(changed.item().name()).isEqualTo("GMV 下滑");
        assertThat(changed.condition()).isEqualTo("周环比下降超过 8%");
        assertThatThrownBy(() ->
                        service.update(
                                ALICE, id, v.item().version(), "旧", gmvDropByArea(8, "alice")))
                .hasMessageContaining("已被其他人修改");
        String board = fx.weekly();
        assertThatThrownBy(() ->
                        service.update(
                                ALICE,
                                id,
                                changed.item().version(),
                                "x",
                                sub(board, List.of(), "alice")))
                .hasMessageContaining("不能把订阅改成告警");

        service.runNow(ALICE, id);
        assertThat(service.runs(ALICE, id)).hasSize(1);
        assertThat(service.get(ALICE, id).last()).isNotNull();
        assertThat(service.assetsUsing("gmv", MonitorFixture.TENANT))
                .containsExactly("告警：GMV 下滑（" + id + "）");
        assertThat(service.assetsUsing("order_cnt", MonitorFixture.TENANT)).isEmpty();

        service.delete(ADMIN, id);
        assertThat(service.list(ALICE, null)).isEmpty();
    }

    @Test
    void eachOwnerHasALimit() {
        for (int i = 0; i < MonitorRules.MAX_PER_OWNER; i++) {
            service.create(ALICE, "GMV " + i, gmvDropByArea(5, "alice"));
        }
        assertThatThrownBy(() -> service.create(ALICE, "one more", gmvDropByArea(5, "alice")))
                .hasMessageContaining("每人最多 20 条告警规则");
    }

    @Test
    void theSchedulerRunsDueItemsOnceAndCollapsesMissedTimes() {
        // Created Tuesday 10:00; the first run is next Monday 09:00.
        ItemView v = service.create(ALICE, "GMV", gmvDropByArea(5, "alice"));
        assertThat(v.next())
                .isEqualTo(LocalDate.of(2026, 12, 21).atTime(9, 0).atZone(ZONE).toInstant());
        assertThat(service.tick()).isEmpty();

        fx.clock.set(LocalDate.of(2026, 12, 21).atTime(9, 0, 30).atZone(ZONE).toInstant());
        List<MonitorRun> ran = service.tick();
        assertThat(ran).singleElement().satisfies(r -> assertThat(r.manual()).isFalse());
        assertThat(service.tick()).isEmpty();

        // Three Mondays missed: one run for the latest of them.
        fx.clock.set(LocalDate.of(2027, 1, 12).atTime(12, 0).atZone(ZONE).toInstant());
        assertThat(service.tick())
                .singleElement()
                .satisfies(r ->
                        assertThat(r.firedAt())
                                .isEqualTo(
                                        LocalDate.of(2027, 1, 11)
                                                .atTime(9, 0)
                                                .atZone(ZONE)
                                                .toInstant()));

        // Paused items do not run; resuming starts from now.
        service.setEnabled(ALICE, v.item().id(), false);
        assertThat(service.get(ALICE, v.item().id()).next()).isNull();
        fx.clock.advance(Duration.ofDays(30));
        assertThat(service.tick()).isEmpty();
        service.setEnabled(ALICE, v.item().id(), true);
        assertThat(service.tick()).isEmpty();
    }

    @Test
    void theInboxIsPrivateAndTracksReading() {
        ItemView v = service.create(SAM, "GMV", gmvDropByArea(5, "alice", "sam"));
        service.runNow(SAM, v.item().id());
        InboxService inboxes = fx.inboxService;
        assertThat(inboxes.unread(ALICE)).isEqualTo(1);
        String id = inboxes.list(ALICE, InboxMessage.Kind.ALERT).get(0).id();
        assertThat(inboxes.list(ALICE, InboxMessage.Kind.SUBSCRIPTION)).isEmpty();
        assertThatThrownBy(() -> inboxes.read(BOB, id)).hasMessage("消息不存在");
        assertThat(inboxes.list(ALICE, InboxMessage.Kind.ALERT, true))
                .extracting(InboxMessage::id)
                .containsExactly(id);
        inboxes.read(ALICE, id);
        assertThat(inboxes.list(ALICE, null, true)).isEmpty();
        assertThat(inboxes.list(ALICE, null)).hasSize(1);
        assertThat(inboxes.unread(ALICE)).isZero();
        assertThat(inboxes.readAll(SAM)).isEqualTo(1);
        assertThat(inboxes.unread(SAM)).isZero();
        // Messages older than 90 days go at the next purge.
        fx.clock.advance(Duration.ofDays(91));
        service.tick();
        assertThat(inboxes.list(ALICE, null)).isEmpty();
    }
}

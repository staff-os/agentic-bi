package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.time.HolidayCalendar;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 从真实会话起点验证每个修改步骤，不能用人工构造的正确中间态代替前一轮。 */
class EditRecoveryTest {
    private static final AtomicInteger RESULTS = new AtomicInteger();
    private static final AgentFixture F =
            new AgentFixture(
                    null,
                    HolidayCalendar.NONE,
                    (actor, targets, version) -> {
                        RESULTS.incrementAndGet();
                        return null;
                    });
    private final Scope owner = DemoModel.steward("edit-owner");
    private final String session = F.agent.createSession(owner, "修改与恢复").id();

    @Test
    void periodEditUsesTheSameCalendarAsTheFirstQuestion() {
        var before = answer("昨天各渠道成交额");
        var revised = answer("改为前天");
        assertThat(revised.dimensions()).isEqualTo(before.dimensions());
        assertThat(revised.time().range().start()).isEqualTo(AgentFixture.ANCHOR.minusDays(2));
        assertThat(revised.time().range().end()).isEqualTo(revised.time().range().start());
    }

    @Test
    void unansweredForeignGroupingCannotDisappearFromTheNextPeriodEdit() {
        answer("上月成交额");
        var followUp = request("Break it down by unsupported division");
        assertThat(followUp).extracting(SessionEvent::type).doesNotContain(EventType.ANSWER);
        stop("缩到昨日");
    }

    @Test
    void oneItemNeedsAnExistingSort() {
        answer("上周按大区统计订单数");
        stop("只给我一个");
        answer("重新说明修改：由小往大排列");
        var selection = answer("仅留一组");
        assertThat(selection.limit()).isOne();
        assertThat(selection.orderBy().getFirst().desc()).isFalse();
    }

    @Test
    void informalDirectionAndLimitKeepTheConfirmedScope() {
        var original = answer("上周各渠道GMV");
        var byValue = answer("小的排在前面");
        assertThat(byValue.orderBy()).hasSize(1);
        assertThat(byValue.orderBy().getFirst().desc()).isFalse();
        var top = answer("只保留第一项");
        assertThat(top.limit()).isEqualTo(1);
        assertThat(top.orderBy()).isEqualTo(byValue.orderBy());
        assertThat(top.time()).isEqualTo(original.time());
        assertThat(top.dimensions()).isEqualTo(original.dimensions());
        stop("按未声明的评定维度升序");
        stop("改为上月");
    }

    private List<SessionEvent> request(String message) {
        long start = F.events.after(session, 0).size();
        F.agent.ask(session, message, owner);
        return F.events.after(session, start);
    }

    private SemanticQuery answer(String message) {
        int before = RESULTS.get();
        var turn = request(message);
        assertThat(RESULTS.get()).as(message + "的实际取数或缓存命中").isEqualTo(before + 1);
        assertThat(turn)
                .as(message)
                .extracting(SessionEvent::type)
                .containsExactly("user_message", "intent", "answer", "turn_done");
        return (SemanticQuery) turn.get(2).payload().get("query");
    }

    private void stop(String message) {
        int before = RESULTS.get();
        var turn = request(message);
        assertThat(RESULTS.get()).as(message + "不取数也不返回缓存").isEqualTo(before);
        assertThat(turn)
                .as(message)
                .extracting(SessionEvent::type)
                .containsExactly(
                        EventType.USER_MESSAGE,
                        EventType.INTENT,
                        EventType.CLARIFICATION,
                        EventType.TURN_DONE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "按重量单位换算",
                "将金额换算成未声明的币种",
                "按设备唯一键去重",
                "请关联另一份数据",
                "按未知维度排序",
                "只取前几项",
                "按数量分层展示"
            })
    void unprovenActionDoesNotSilentlyLeaveTheOldScope(String text) {
        answer("上月各省成交额");
        stop(text);
        stop("换上月");
        stop("看退款金额");
        stop("按大区分组");
    }

    @ParameterizedTest
    @ValueSource(strings = {"前两名就行", "只取前2项", "只显示头两个", "给我排名前二", "仅保留前两行", "取前2个结果", "截取前两条即可"})
    void rankAndChangeMonth(String text) {
        var base = answer("上周各省成交额");
        var top = answer(text);
        assertThat(top.limit()).isEqualTo(2);
        assertThat(top.orderBy()).containsExactly(new SemanticQuery.OrderBy("gmv", true));
        var changed = answer("换上月");
        assertThat(changed.orderBy()).isEqualTo(top.orderBy());
        assertThat(changed.limit()).isEqualTo(2);
        assertThat(changed.dimensions()).isEqualTo(base.dimensions());
        assertThat(changed.time().range().relative()).isEqualTo("last_month");
    }

    @Test
    void rankedSubsetAndItsRemovalPersistWithoutReordering() {
        var base = answer("上周各省退款金额");
        var sorted = answer("按退款金额从低到高排");
        assertThat(sorted.orderBy().getFirst().desc()).isFalse();
        var first = answer("仅显示第一位");
        assertThat(first.limit()).isEqualTo(1);
        assertThat(first.orderBy()).isEqualTo(sorted.orderBy());
        var later = answer("八月呢");
        assertThat(later.limit()).isEqualTo(1);
        assertThat(later.orderBy()).isEqualTo(sorted.orderBy());
        assertThat(later.time()).isNotEqualTo(base.time());
        assertThat(answer("前三项全部显示").limit()).isEqualTo(3);
        var all = answer("取消排名限制，保持原来顺序");
        assertThat(all.limit()).isNull();
        assertThat(all.orderBy()).isEqualTo(sorted.orderBy());
        assertThat(all.time()).isEqualTo(later.time());
        stop("只返回第2名");
        stop("改到上个月");
    }

    @Test
    void failedFirstQuestionCannotSeedShortEdits() {
        stop("上周按未知楼栋分组统计成交额");
        stop("按渠道分组");
        stop("改看退款金额");
        stop("换成上周");
        var reset = answer("新问题，上个月各渠道成交额");
        assertThat(reset.metrics().getFirst().metric()).isEqualTo("gmv");
    }

    @Test
    void oldDialogueWithUnresolvedRankingDoesNotResetPending() {
        answer("上周各省成交额");
        F.events.append(session, EventType.USER_MESSAGE, Map.of("text", "仅列第1位"));
        F.events.append(session, EventType.INTENT, Map.of());
        F.events.append(session, EventType.DIALOGUE, Map.of());
        F.events.append(session, EventType.TURN_DONE, Map.of());
        stop("十月呢");
        stop("按渠道分组");
    }

    @Test
    void subsetGroupAndMeasureRequireExistingBindings() {
        var pair = answer("昨天成交额和订单数分别是多少");
        var one = answer("只保留订单数");
        assertThat(pair.metrics())
                .extracting(SemanticQuery.MetricRef::metric)
                .containsExactlyInAnyOrder("gmv", "order_cnt");
        assertThat(one.metrics()).containsExactly(SemanticQuery.MetricRef.of("order_cnt"));
        var first = answer("按大区分组");
        assertThat(answer("再加上渠道分组").dimensions()).hasSize(2);
        var reduced = answer("仅保留渠道分组");
        assertThat(reduced.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("channel"));
        assertThat(answer("将渠道改为大区分组")).isEqualTo(first);
        assertThat(answer("撤回上一轮的维度调整")).isEqualTo(reduced);
        assertThat(answer("取消分组显示总计")).isEqualTo(one);
        stop("只保留省份分组");
        stop("昨天呢");
    }

    @Test
    void checkTheRemainderAfterRemovingAValue() {
        var one = answer("上月搜索的成交额");
        var two = answer("再加上直播");
        assertThat(two.filters().value()).isEqualTo(List.of("搜索", "直播"));
        assertThat(answer("再剔除直播，仅保留搜索")).isEqualTo(one);
        answer("再加上直播");
        stop("去掉直播，只保留直播");
        stop("八月呢");
    }

    @Test
    void unauthorizedRankingCannotBecomeAValidCachedEdit() {
        answer("昨天各渠道订单数");
        answer("按订单数降序");
        int before = RESULTS.get();
        var start = F.events.after(session, 0).getLast().seq();
        F.agent.ask(session, "请仅列第1名", DemoModel.guest(owner.userId()));
        assertThat(F.events.after(session, start))
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);
        assertThat(RESULTS.get()).isEqualTo(before);
        stop("换成本月");
    }

    @Test
    void keepOldScopeWhenAskedForAnotherMetricThenDivision() {
        var original = answer("上周华东各渠道成交额");
        var other = answer("看退款金额");
        assertThat(other.metrics().getFirst().metric()).isEqualTo("refund_amount");
        assertThat(other.dimensions()).isEqualTo(original.dimensions());
        assertThat(other.time()).isEqualTo(original.time());
        var quotient = answer("改成退款金额除以成交额");
        assertThat(quotient.metrics())
                .extracting(SemanticQuery.MetricRef::metric)
                .containsExactly("refund_amount", "gmv");
        assertThat(quotient.derived().getFirst().expr()).isEqualTo("ratio(refund_amount, gmv)");
        assertThat(quotient.dimensions()).isEqualTo(original.dimensions());
        assertThat(quotient.filters()).isEqualTo(original.filters());
        var regroup = answer("按省份分开列");
        assertThat(regroup.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("province"));
        assertThat(regroup.derived()).isEqualTo(quotient.derived());
        var reversed = answer("公式换为成交额除以退款金额");
        assertThat(reversed.derived().getFirst().expr()).isEqualTo("ratio(gmv, refund_amount)");
        assertThat(reversed.dimensions()).isEqualTo(regroup.dimensions());
        assertThat(reversed.filters()).isEqualTo(regroup.filters());
        assertThat(reversed.time()).isEqualTo(regroup.time());
        assertThat(answer("取消分组").dimensions()).isEmpty();
        stop("改成成交额除以未知指标");
        stop("上月呢");
    }

    @Test
    void statusOnlyMembersAreRecheckedAndExplicitlyReplaceable() {
        var initial = answer("昨天各大区订单数");
        var filtered = answer("只取搜索");
        assertThat(filtered.filters().value()).isEqualTo("搜索");
        assertThat(filtered.dimensions()).isEqualTo(initial.dimensions());
        var changed = answer("从搜索换成直播");
        assertThat(changed.filters().value()).isEqualTo("直播");
        assertThat(answer("限定渠道是线下").filters().value()).isEqualTo("线下");
        assertThat(answer("只看搜索的").filters().value()).isEqualTo("搜索");
        var kept = answer("只保留搜索，日期和分组不变");
        assertThat(kept.filters().value()).isEqualTo("搜索");
        stop("只取未知名称");
        assertThat(answer("把刚才的筛选改成渠道为推荐").filters().value()).isEqualTo("推荐");
        stop("只取未知名称，换上月");
        stop("把刚才的筛选改成渠道为线下");
        stop("只取不明确的值");
        stop("把刚才的筛选改成渠道为线下");
    }

    @Test
    void keepSortedMeasureWithExactSourceAndUnits() {
        answer("上周各渠道的成交额");
        var ranked = answer("仅列出前两名");
        var replacement = answer("看退款金额");
        assertThat(replacement.time()).isEqualTo(ranked.time());
        assertThat(replacement.dimensions()).isEqualTo(ranked.dimensions());
        assertThat(replacement.limit()).isEqualTo(2);
        assertThat(replacement.orderBy())
                .containsExactly(new SemanticQuery.OrderBy("refund_amount", true));
        stop("看订单数");
        stop("换本月");
    }

    @Test
    void stopWhenNewFormulaWouldSilentlyDiscardASubset() {
        var base =
                F.queries
                        .parser()
                        .parse(
                                """
                                {"version":"semq/v1","dataset":"ds_trade","metrics":[{"metric":"gmv","projection":{"operation":"subset","field":"channel","value":"推荐"}},"gmv"],"derived":[{"name":"share","expr":"ratio(projected_measure, gmv)"}],"time":{"range":"last_month"}}
                                """);
        F.events.append(
                session,
                EventType.ANSWER,
                Map.of("query", base, "result", F.queries.execute(base, owner)));
        stop("改为退款金额除以成交额");
        stop("时间改成上周");
    }

    @Test
    void missingScopeCannotBeBypassedByAnotherShortFailure() {
        answer("上月按大区的成交额");
        stop("按照自定义单位换算");
        stop("只取未知名称");
        stop("筛选改为渠道是线下");
        stop("换昨天");
    }

    @Test
    void dynamicStatusAndDurationHaveSeparateRoles() {
        var isolated = new AgentFixture();
        var store = new org.springframework.jdbc.core.JdbcTemplate(isolated.warehouse);
        store.update(
                "UPDATE fct_trade_di SET channel=CASE WHEN channel='搜索' THEN '已登记' ELSE '待复核' END");
        var dimension = isolated.semantics.current(owner).dimension("channel").orElseThrow();
        isolated.semantics.update(b -> {
            b.putDimension(
                    new io.staffos.semantic.model.Dimension(
                            dimension.key(),
                            "受理状态",
                            List.of("状态"),
                            dimension.domain(),
                            dimension.type(),
                            dimension.parent(),
                            List.of()));
            b.putMetric(
                    new io.staffos.semantic.model.Metric(
                            "processing",
                            "办理耗时",
                            List.of(),
                            "",
                            "trade",
                            io.staffos.semantic.model.Enums.MetricType.ATOMIC,
                            "秒",
                            "number",
                            io.staffos.semantic.model.Enums.Polarity.NEUTRAL,
                            "processing@v1",
                            "qa",
                            List.of(),
                            null));
            b.putCaliber(
                    new io.staffos.semantic.model.MetricCaliber(
                            "processing@v1",
                            "processing",
                            1,
                            "ds_trade",
                            new io.staffos.semantic.model.Aggregation(
                                    io.staffos.semantic.model.Enums.AggFunction.AVG,
                                    "visit_user_cnt"),
                            null,
                            null,
                            List.of(),
                            "dt",
                            io.staffos.semantic.model.Enums.Additivity.NON_ADDITIVE,
                            "",
                            null,
                            null,
                            io.staffos.semantic.model.Enums.CaliberStatus.ACTIVE,
                            null,
                            null,
                            null,
                            null,
                            null));
            return b;
        });
        var id = isolated.agent.createSession(owner, "处理状态").id();
        for (String text : List.of("上周各省份办理耗时", "只看待复核的", "限定受理状态是已登记", "由短到长", "只取前两项", "换上月")) {
            long start = isolated.events.after(id, 0).size();
            isolated.agent.ask(id, text, owner);
            var events = isolated.events.after(id, start);
            assertThat(events).as(text).extracting(SessionEvent::type).contains(EventType.ANSWER);
            var q = (SemanticQuery) events.get(2).payload().get("query");
            assertThat(q.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("province"));
            if (text.equals("换上月")) {
                assertThat(q.filters().value()).isEqualTo("已登记");
                assertThat(q.time().range().relative()).isEqualTo("last_month");
                assertThat(q.limit()).isEqualTo(2);
                assertThat(q.orderBy())
                        .containsExactly(new SemanticQuery.OrderBy("processing", false));
            }
        }
    }

    @Test
    void clusterAndMeasureMutationsStayInTheSameScope() {
        var initial = answer("九月各渠道成交额");
        var changed = answer("改为统计退款金额");
        assertThat(changed.time()).isEqualTo(initial.time());
        assertThat(changed.dimensions()).isEqualTo(initial.dimensions());
        var group = answer("按大区汇总替换渠道");
        assertThat(group.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("area"));
        var swapped = answer("再按省份统计，替换大区分组");
        assertThat(swapped.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("province"));
        var date = answer("还是看上周的");
        assertThat(date.time().range().relative()).isEqualTo("last_week");
        assertThat(answer("不分组了").dimensions()).isEmpty();
        var total = answer("改看成交额合计");
        assertThat(total.metrics().getFirst().metric()).isEqualTo("gmv");
        stop("改看支付转化率合计");
    }

    @Test
    void removeJustOneScopeAndKeepNamedCondition() {
        answer("十月各渠道成交额");
        answer("只取福建和江苏");
        answer("限定大区为华东");
        var single = answer("只保留江苏，大区不变");
        assertThat(single.filters().leaves()).hasSize(2);
        var changed = answer("去掉省份限定，按大区分组");
        assertThat(changed.filters().field()).isEqualTo("area");
        assertThat(changed.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("area"));
        assertThat(answer("取消按大区分组").dimensions()).isEmpty();
    }

    @Test
    void explicitDirectionAndLimitMustAgree() {
        answer("上周各渠道成交额");
        var lowest = answer("改成最少的三名，最少的在前");
        assertThat(lowest.limit()).isEqualTo(3);
        assertThat(lowest.orderBy().getFirst().desc()).isFalse();
        stop("改成最少的三名，最高的在前");
        stop("上周呢");
    }

    @Test
    void explicitFreshAndUndoOnlyTheLastDateChange() {
        var old = answer("上月各渠道成交额");
        var updated = answer("统计上周");
        assertThat(updated.time().range().relative()).isEqualTo("last_week");
        assertThat(answer("撤销上一次时间调整")).isEqualTo(old);
        answer("只取江苏");
        stop("撤回刚才的日期变更");
        var fresh = answer("另一个问题：昨天订单数是多少");
        assertThat(fresh.filters()).isNull();
        assertThat(fresh.dimensions()).isEmpty();
        assertThat(fresh.metrics().getFirst().metric()).isEqualTo("order_cnt");
    }

    @Test
    void bindActionByTheStatusDimensionsOwnLabel() {
        var isolated = new AgentFixture();
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(isolated.warehouse);
        jdbc.update(
                "UPDATE fct_trade_di SET channel=CASE WHEN channel='搜索' THEN '准时' ELSE '延迟' END");
        var d = isolated.semantics.current(owner).dimension("channel").orElseThrow();
        isolated.semantics.update(b ->
                b.putDimension(
                        new io.staffos.semantic.model.Dimension(
                                d.key(),
                                "送达状态",
                                List.of(),
                                d.domain(),
                                d.type(),
                                d.parent(),
                                List.of())));
        var id = isolated.agent.createSession(owner, "核对动作").id();
        isolated.agent.ask(id, "上月各大区成交额", owner);
        for (var value : List.of("准时", "延迟")) {
            var message = (value.equals("准时") ? "只看" : "改为") + value + "送达的";
            long from = isolated.events.after(id, 0).getLast().seq();
            isolated.agent.ask(id, message, owner);
            var reply = isolated.events.after(id, from);
            assertThat(reply).as(message).extracting(SessionEvent::type).contains(EventType.ANSWER);
            var query = (SemanticQuery) reply.get(2).payload().get("query");
            assertThat(query.filters().field()).isEqualTo("channel");
            assertThat(query.filters().value()).isEqualTo(value);
        }
        long before = isolated.events.after(id, 0).getLast().seq();
        isolated.agent.ask(id, "只看准时出发的", owner);
        assertThat(isolated.events.after(id, before))
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);
    }

    @Test
    void chatAndUnitDefinitionAreNotEditingFailures() {
        answer("上周各品类期末库存");
        assertThat(request("谢谢")).extracting(SessionEvent::type).contains(EventType.DIALOGUE);
        assertThat(request("期末库存的单位是什么"))
                .extracting(SessionEvent::type)
                .contains(EventType.DIALOGUE);
        var next = answer("换上月");
        assertThat(next.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("category"));
        stop("由短到长排列");
        stop("换昨天");
    }

    @ParameterizedTest
    @ValueSource(strings = {"visit_user_cnt", "pay_user_cnt"})
    void presenceSwitchOnlyChangesOneColumn(String key) {
        var base =
                F.queries
                        .parser()
                        .parse(
                                """
                                {"version":"semq/v1","dataset":"ds_trade","metrics":["gmv"],"filters":{"and":[{"field":"province","op":"eq","value":"江苏"},{"field":"%s","op":"is_null","value":true}]},"time":{"range":"last_month"}}
                                """
                                        .formatted(key));
        F.events.append(
                session,
                EventType.ANSWER,
                Map.of(
                        "query",
                        base,
                        "result",
                        F.queries.execute(base, owner),
                        "understood",
                        List.of("计算：原始数值为空")));
        var next = answer("换成有填的");
        assertThat(next.filters().and().getFirst()).isEqualTo(base.filters().and().getFirst());
        assertThat(next.filters().and().getLast().field()).isEqualTo(key);
        assertThat(next.filters().and().getLast().op()).isEqualTo("is_null");
        assertThat(next.filters().and().getLast().value()).isEqualTo(false);
        var grouped = answer("按渠道分组");
        assertThat(grouped.filters()).isEqualTo(next.filters());
        var changed = answer("日期改成11月6日");
        assertThat(changed.filters()).isEqualTo(next.filters());
        stop("取消未填的条件");
        stop("改成十月");
        var cleared = answer("重新说明修改：取消非空筛选");
        assertThat(cleared.filters()).isEqualTo(base.filters().and().getFirst());
        assertThat(cleared.dimensions()).isEqualTo(grouped.dimensions());
        assertThat(cleared.time()).isEqualTo(changed.time());
    }

    @Test
    void twoPresenceColumnsRequireExplicitTarget() {
        var base =
                F.queries
                        .parser()
                        .parse(
                                """
                                {"version":"semq/v1","dataset":"ds_trade","metrics":["gmv"],"filters":{"and":[{"field":"pay_user_cnt","op":"is_null","value":true},{"field":"visit_user_cnt","op":"is_null","value":false}]},"time":{"range":"last_week"}}
                                """);
        F.events.append(
                session,
                EventType.ANSWER,
                Map.of("query", base, "result", F.queries.execute(base, owner)));
        stop("换成非空的");
        stop("按大区分组");
        var changed = answer("重新说明修改：改为访问用户数没填的");
        assertThat(changed.filters().and().getFirst()).isEqualTo(base.filters().and().getFirst());
        assertThat(changed.filters().and().getLast().value()).isEqualTo(true);
        stop("新增条件访问用户数有值");
        stop("昨天呢");
    }

    @ParameterizedTest
    @ValueSource(strings = {"上月呢", "按渠道分组", "再按成交额升序", "改看退款金额"})
    void noImplicitContinuationAfterFailedEdit(String next) {
        answer("上周各大区成交额");
        answer("只看省份为江苏");
        stop("昨天，按无权核对的分类分组");
        stop(next);
        stop("本月呢");
    }

    @Test
    void ordinaryClarificationIsAlsoABarrier() {
        answer("上周华东各渠道成交额");
        stop("按尚未定义的维度分组");
        stop("上个月呢");
    }

    @Test
    void dynamicValuesDoNotBecomeAPublishedVersionChange() {
        var isolated = new AgentFixture();
        var store = new org.springframework.jdbc.core.JdbcTemplate(isolated.warehouse);
        store.update("UPDATE fct_trade_di SET channel=? WHERE channel=?", "直销专线", "搜索");
        var d = isolated.semantics.current(owner).dimension("channel").orElseThrow();
        isolated.semantics.update(b ->
                b.putDimension(
                        new io.staffos.semantic.model.Dimension(
                                d.key(),
                                d.name(),
                                d.synonyms(),
                                d.domain(),
                                d.type(),
                                d.parent(),
                                List.of())));
        var published = isolated.semantics.current(owner);
        var found =
                new io.staffos.agent.nlq.EntityLookup(isolated.queries)
                        .within(
                                "直销专线呢",
                                published,
                                List.of("ds_trade"),
                                owner,
                                io.staffos.agent.nlq.Turn.NEW);
        assertThat(found.model().dimension("channel").orElseThrow().findValue("直销专线")).isPresent();
        assertThat(published.dimension("channel").orElseThrow().findValue("直销专线")).isEmpty();
        var id = isolated.agent.createSession(owner, "动态取值").id();
        var how = new AgentService.Ask(false, null, List.of("ds_trade"));
        isolated.agent.ask(id, "上周退款金额合计", owner, how);
        long first = isolated.events.after(id, 0).getLast().seq();
        isolated.agent.ask(id, "直销专线呢", owner, how);
        var events = isolated.events.after(id, first);
        assertThat(events).extracting(SessionEvent::type).contains(EventType.ANSWER);
        var q = (SemanticQuery) events.get(2).payload().get("query");
        assertThat(q.filters().value()).isEqualTo("直销专线");
        assertThat(q.time().range().relative()).isEqualTo("last_week");
        var previous = events.getLast().seq();
        isolated.semantics.update(b -> b.version(published.version() + 1));
        isolated.agent.ask(id, "改为昨天", owner, how);
        assertThat(isolated.events.after(id, previous))
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);
    }

    @Test
    void latestWindowRebindsThePreviousPeriodForBothEditingPaths() {
        var original = comparison("上周退款金额环比");
        assertThat(original.time().compare()).containsExactly("wow");
        var rolling = comparison("近十四天呢");
        assertThat(rolling.time().compare()).containsExactly("pop");
        var model = F.semantics.current(owner);
        var ds = model.dataset("ds_trade").orElseThrow();
        assertThat(
                        new QueryEdits(original, ds, model, F.queries, owner)
                                .apply("换成近三周")
                                .time()
                                .compare())
                .containsExactly("pop");
        assertThat(
                        new QueryEdits(original, ds, model, F.queries, owner)
                                .apply("时间改成上月")
                                .time()
                                .compare())
                .containsExactly("mom");
        assertThat(
                        new QueryEdits(original, ds, model, F.queries, owner)
                                .apply("时间改成昨日")
                                .time()
                                .compare())
                .containsExactly("dod");
    }

    /** 对比期另有基期数据核实，实际查询次数与简单汇总不同。仍只允许交付一份答案。 */
    private SemanticQuery comparison(String text) {
        var turn = request(text);
        assertThat(turn)
                .as(text)
                .extracting(SessionEvent::type)
                .containsExactly("user_message", "intent", "answer", "turn_done");
        return (SemanticQuery) turn.get(2).payload().get("query");
    }

    @Test
    void interruptionBeforeAnyResponseCannotBeSkipped() {
        var original = answer("上周各渠道成交额");
        F.events.append(session, EventType.USER_MESSAGE, Map.of("text", "只看福建"));
        F.events.append(session, EventType.INTENT, Map.of("intent", "QUERY"));
        stop("昨天呢");
        stop("再按省份分组");
        var replayed = answer("恢复到第1轮");
        assertThat(replayed).isEqualTo(original);
    }

    @Test
    void directMetricChangeKeepsTheOriginalGroupsAndWindow() {
        var original = answer("上周华东各渠道成交额");
        var next = answer("换成退款金额");
        assertThat(next.metrics())
                .extracting(SemanticQuery.MetricRef::metric)
                .containsExactly("refund_amount");
        assertThat(next.dimensions()).isEqualTo(original.dimensions());
        assertThat(next.filters()).isEqualTo(original.filters());
        assertThat(next.time()).isEqualTo(original.time());
    }

    @Test
    void consecutiveDatesAndMembershipChanges() {
        answer("上周各渠道成交额");
        var two = answer("只看省份为江苏和浙江");
        var three = answer("再加上上海");
        assertThat(three.filters().value()).isEqualTo(List.of("江苏", "浙江", "上海"));
        var changed = answer("把浙江换成福建");
        assertThat(changed.filters().value()).isEqualTo(List.of("江苏", "福建", "上海"));
        var one = answer("只保留福建");
        assertThat(one.filters().value()).isEqualTo("福建");
        var month = answer("日期改为十一月最后三天");
        assertThat(month.time().range().start()).isEqualTo(java.time.LocalDate.of(2026, 11, 28));
        assertThat(month.time().range().end()).isEqualTo(java.time.LocalDate.of(2026, 11, 30));
        var date = answer("改到十一月二十日");
        assertThat(date.time().range().start()).isEqualTo(java.time.LocalDate.of(2026, 11, 20));
        var range = answer("时间换成10月29日至11月3日");
        assertThat(range.time().range().start()).isEqualTo(java.time.LocalDate.of(2026, 10, 29));
        assertThat(range.time().range().end()).isEqualTo(java.time.LocalDate.of(2026, 11, 3));
        assertThat(range.filters()).isEqualTo(one.filters());
        assertThat(range.dimensions()).isEqualTo(two.dimensions());
        assertThat(answer("撤销上次修改")).isEqualTo(date);
        assertThat(answer("再按省份分组").dimensions()).hasSize(2);
        assertThat(answer("恢复到第2轮")).isEqualTo(two);
    }

    @Test
    void failedMultiClauseCanOnlyBeReplacedExplicitly() {
        var base = answer("上月按省份的成交额");
        stop("只看渠道为直播，日期改为二月三十日");
        stop("改成上周");
        var reset = answer("重新说明修改：只看渠道为线下，日期改为九月");
        assertThat(reset.filters().value()).isEqualTo("线下");
        assertThat(reset.time().range().start()).isEqualTo(java.time.LocalDate.of(2026, 9, 1));
        assertThat(reset.dimensions()).isEqualTo(base.dimensions());
        assertThat(answer("撤销上次修改")).isEqualTo(base);
    }

    @Test
    void freshRequestDoesNotInheritAnInterruptedTask() {
        answer("上周各渠道成交额");
        stop("新增条件省份为未知地址");
        var next = answer("昨天的订单数是多少");
        assertThat(next.filters()).isNull();
        assertThat(next.dimensions()).isEmpty();
        assertThat(next.metrics().getFirst().metric()).isEqualTo("order_cnt");
    }

    @Test
    void cancelThenChangeDateKeepsTheSuccessfulState() {
        var original = answer("昨天各品类期末库存");
        stop("限定品类为未授权对象");
        stop("按大区分组");
        var before = RESULTS.get();
        var cancellation = request("取消上一次修改");
        assertThat(cancellation)
                .extracting(SessionEvent::type)
                .containsExactly("user_message", "intent", "dialogue", "turn_done");
        assertThat(RESULTS.get()).isEqualTo(before);
        var restored = answer("时间改为十一月最后一天");
        assertThat(restored.metrics()).isEqualTo(original.metrics());
        assertThat(restored.dimensions()).isEqualTo(original.dimensions());
        assertThat(restored.time().range().end()).isEqualTo(java.time.LocalDate.of(2026, 11, 30));
        assertThat(restored.time().range().start()).isEqualTo(restored.time().range().end());
    }

    @Test
    void changedIdentityOrModelCannotReopenTheAnswer() {
        answer("上周各渠道的成交额");
        int before = RESULTS.get();
        var low = DemoModel.guest(owner.userId());
        var start = F.events.after(session, 0).getLast().seq();
        F.agent.ask(session, "恢复到第一轮", low);
        var stopped = F.events.after(session, start);
        assertThat(stopped)
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);
        assertThat(stopped.toString()).doesNotContain("gmv", "成交额", "channel");
        assertThat(RESULTS.get()).isEqualTo(before);
        assertThatThrownBy(() -> F.agent.ask(session, "恢复到第一轮", DemoModel.steward("other")))
                .isInstanceOf(BiException.class);
        assertThat(RESULTS.get()).isEqualTo(before);
        var isolated = new AgentFixture();
        var id = isolated.agent.createSession(owner, "过期快照").id();
        isolated.agent.ask(id, "上周各渠道的成交额", owner);
        long previous = isolated.events.after(id, 0).getLast().seq();
        isolated.semantics.update(builder -> builder.version(9001));
        isolated.agent.ask(id, "改为本月", owner);
        assertThat(isolated.events.after(id, previous))
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);
    }

    @Test
    void delayedResponsesAndDuplicateSubmissionsNeverReplaceTheLastAnswer() throws Exception {
        var base = answer("上周各渠道的成交额");
        var all = F.events.after(session, 0);
        var prior = all.get(2);
        var saved = answer("只看省份为浙江");
        F.events.append(session, EventType.ANSWER, prior.payload());
        assertThat(answer("时间改为九月").filters()).isEqualTo(saved.filters());
        var duplicates = new AtomicInteger();
        try (var ignored =
                F.events.subscribe(
                        session,
                        e -> {
                            if (e.type().equals(EventType.USER_MESSAGE)) {
                                assertThatThrownBy(() -> F.agent.ask(session, "上周呢", owner))
                                        .isInstanceOf(BiException.class);
                                duplicates.incrementAndGet();
                            }
                        })) {
            assertThat(answer("恢复到第一轮")).isEqualTo(base);
        }
        assertThat(duplicates.get()).isOne();
    }

    @Test
    void preserveBothSidesOfRatioAndTheScopeOfAnAverage() {
        String body =
                """
                {"version":"semq/v1","dataset":"ds_trade","metrics":[{"metric":"gmv","projection":{"operation":"subset","field":"channel","value":"推荐"}},"gmv"],"derived":[{"name":"share","expr":"ratio(projected_measure, gmv)"}],"time":{"range":"last_month"}}
                """;
        var original = F.queries.parser().parse(body);
        F.events.append(
                session,
                EventType.ANSWER,
                Map.of("query", original, "result", F.queries.execute(original, owner)));
        var sorted = answer("按大区分组，再按计算结果降序，取前三名");
        assertThat(sorted.limit()).isEqualTo(3);
        stop("日期改成八月，新增条件省份为未确定名称");
        stop("反转排序");
        var reverse = answer("按最后一次成功的结果继续，顺序倒过来");
        assertThat(reverse.orderBy().getFirst().desc()).isFalse();
        assertThat(reverse.time()).isEqualTo(original.time());
        assertThat(reverse.limit()).isEqualTo(3);
        assertThat(reverse.metrics()).isEqualTo(original.metrics());
        assertThat(reverse.derived()).isEqualTo(original.derived());
        var replaced = answer("只把分子换成退款金额，分母不变");
        assertThat(replaced.metrics().getFirst().metric()).isEqualTo("refund_amount");
        assertThat(replaced.metrics().getFirst().projection())
                .isEqualTo(original.metrics().getFirst().projection());
        assertThat(replaced.metrics().getLast()).isEqualTo(original.metrics().getLast());
        assertThat(replaced.orderBy()).isEqualTo(reverse.orderBy());
        assertThat(replaced.limit()).isEqualTo(reverse.limit());
        stop("分子换成订单数");
        stop("排序反过来");
        assertThat(answer("恢复到第1轮")).isEqualTo(sorted);
    }

    @Test
    void averageProjectionIsNeverReducedToItsAnchorCount() {
        var test = new AgentFixture();
        var scope = DemoModel.steward("mean");
        var id = test.agent.createSession(scope, "均值").id();
        test.semantics.update(b -> {
            b.putMetric(
                    new io.staffos.semantic.model.Metric(
                            "records",
                            "业务记录数",
                            List.of(),
                            "",
                            "trade",
                            io.staffos.semantic.model.Enums.MetricType.ATOMIC,
                            "条",
                            "number",
                            io.staffos.semantic.model.Enums.Polarity.NEUTRAL,
                            "records@v1",
                            "qa",
                            List.of(),
                            null));
            b.putCaliber(
                    new io.staffos.semantic.model.MetricCaliber(
                            "records@v1",
                            "records",
                            1,
                            "ds_trade",
                            new io.staffos.semantic.model.Aggregation(
                                    io.staffos.semantic.model.Enums.AggFunction.COUNT, "dt"),
                            null,
                            null,
                            List.of(),
                            "dt",
                            io.staffos.semantic.model.Enums.Additivity.ADDITIVE,
                            "",
                            null,
                            null,
                            io.staffos.semantic.model.Enums.CaliberStatus.ACTIVE,
                            null,
                            null,
                            null,
                            null,
                            null));
            return b;
        });
        var query =
                test.queries
                        .parser()
                        .parse(
                                """
                                {"version":"semq/v1","dataset":"ds_trade","metrics":[{"metric":"records","projection":{"operation":"average","field":"visit_user_cnt"}}],"time":{"range":"last_week"}}
                                """);
        test.events.append(
                id,
                EventType.ANSWER,
                Map.of("query", query, "result", test.queries.execute(query, scope)));
        for (String text : List.of("改为11月3日", "按渠道分组", "再按结果从低到高排", "取前两名", "反转排序")) {
            long from = test.events.after(id, 0).getLast().seq();
            test.agent.ask(id, text, scope);
            var next = test.events.after(id, from);
            assertThat(next).as(text).extracting(SessionEvent::type).contains(EventType.ANSWER);
            var edited = (SemanticQuery) next.get(2).payload().get("query");
            assertThat(edited.metrics()).isEqualTo(query.metrics());
            assertThat(edited.time().range().start())
                    .isEqualTo(java.time.LocalDate.of(2026, 11, 3));
        }
    }
}

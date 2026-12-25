package io.staffos.agent;

import io.staffos.semantic.model.BusinessEvent;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * 已知原因的归因样例。先把上周数据还原成与前一周相同，再按 {@code effects} 制造变化，因此真正的原因是确定的。{@code cause} 按业务事实标注，不得按运行结果修改。
 */
final class AttributionCases {
    /** 2026-12-07 至 2026-12-13 是演示日期的上周。 */
    static final LocalDate MONDAY = LocalDate.of(2026, 12, 7);

    /** 上周满足条件的行，把成交类字段和访问人数分别乘以系数。 */
    record Effect(String where, double trade, double visits) {}

    /**
     * 一道样例。
     *
     * @param cause 应当写成主要原因的事件名称，为空表示不应写主要原因
     */
    record Case(
            String id,
            String question,
            List<Effect> effects,
            List<BusinessEvent> events,
            @Nullable String cause) {}

    private AttributionCases() {}

    private static Effect drop(String where, double factor) {
        return new Effect(where, factor, factor);
    }

    private static BusinessEvent event(
            String type,
            String name,
            int from,
            List<String> metrics,
            Map<String, List<String>> scope) {
        return new BusinessEvent(
                "ev_" + name,
                type,
                name,
                MONDAY.plusDays(from),
                MONDAY.plusDays(from + 6L),
                metrics,
                scope,
                "样例",
                0.8);
    }

    private static BusinessEvent incident(String name, Map<String, List<String>> scope) {
        return event("incident", name, 0, List.of("gmv", "order_cnt"), scope);
    }

    private static Map<String, List<String>> in(String area, String province) {
        return Map.of("area", List.of(area), "province", List.of(province));
    }

    private static Map<String, List<String>> in(String area, String province, String channel) {
        return Map.of(
                "area", List.of(area), "province", List.of(province), "channel", List.of(channel));
    }

    private static final List<String> AREAS = List.of("华东", "华南", "华北");
    private static final String GMV = "为什么上周GMV下滑了";

    static final List<Case> ALL =
            List.of(
                    // 事件范围与实际下滑一致
                    new Case(
                            "province",
                            GMV,
                            List.of(drop("province = '上海'", 0.6)),
                            List.of(incident("上海仓停电", in("华东", "上海"))),
                            "上海仓停电"),
                    new Case(
                            "province-channel",
                            GMV,
                            List.of(drop("province = '上海' AND channel = '直播'", 0.2)),
                            List.of(incident("上海直播间断网", in("华东", "上海", "直播"))),
                            "上海直播间断网"),
                    new Case(
                            "area-channel",
                            GMV,
                            List.of(drop("area = '华东' AND channel = '直播'", 0.3)),
                            List.of(
                                    incident(
                                            "华东推流故障",
                                            Map.of(
                                                    "area",
                                                    List.of("华东"),
                                                    "channel",
                                                    List.of("直播")))),
                            "华东推流故障"),
                    new Case(
                            "channel",
                            GMV,
                            List.of(drop("channel = '搜索'", 0.6)),
                            List.of(
                                    incident(
                                            "搜索服务降级",
                                            Map.of("area", AREAS, "channel", List.of("搜索")))),
                            "搜索服务降级"),
                    new Case(
                            "area-filter",
                            "为什么上周华东GMV下滑了",
                            List.of(drop("province = '江苏'", 0.6)),
                            List.of(incident("江苏暴雪停运", in("华东", "江苏"))),
                            "江苏暴雪停运"),
                    new Case(
                            "channel-filter",
                            "为什么上周直播GMV下滑了",
                            List.of(drop("province = '浙江' AND channel = '直播'", 0.3)),
                            List.of(incident("浙江主播停播", in("华东", "浙江", "直播"))),
                            "浙江主播停播"),
                    new Case(
                            "asked-dimension",
                            "为什么上周各渠道GMV下滑了",
                            List.of(drop("province = '浙江'", 0.5)),
                            List.of(incident("浙江物流中断", in("华东", "浙江"))),
                            "浙江物流中断"),
                    new Case(
                            "orders",
                            "为什么上周订单数下滑了",
                            List.of(drop("province = '北京'", 0.4)),
                            List.of(incident("北京下单接口异常", in("华北", "北京"))),
                            "北京下单接口异常"),
                    new Case(
                            "two-provinces",
                            GMV,
                            List.of(drop("province IN ('上海', '浙江')", 0.7)),
                            List.of(
                                    incident(
                                            "沪浙冷链停运",
                                            Map.of(
                                                    "area",
                                                    List.of("华东"),
                                                    "province",
                                                    List.of("上海", "浙江")))),
                            "沪浙冷链停运"),
                    new Case(
                            "conversion",
                            "为什么上周支付转化率下降了",
                            List.of(new Effect("province = '上海'", 1, 2)),
                            List.of(
                                    event(
                                            "incident",
                                            "上海支付页超时",
                                            0,
                                            List.of("pay_cvr"),
                                            in("华东", "上海"))),
                            "上海支付页超时"),
                    // 同期有多个事件，只有一个与下滑位置一致
                    new Case(
                            "two-events-same-area",
                            GMV,
                            List.of(drop("province = '江苏'", 0.5)),
                            List.of(
                                    incident("上海门店检修", in("华东", "上海")),
                                    incident("江苏仓库火灾", in("华东", "江苏"))),
                            "江苏仓库火灾"),
                    new Case(
                            "two-events-channel",
                            GMV,
                            List.of(drop("province = '广东'", 0.5)),
                            List.of(
                                    incident(
                                            "线下收银故障",
                                            Map.of("area", AREAS, "channel", List.of("线下"))),
                                    incident("广东台风停工", in("华南", "广东"))),
                            "广东台风停工"),
                    // 事件存在，但下滑发生在别处
                    new Case(
                            "other-province",
                            GMV,
                            List.of(drop("province = '浙江'", 0.5)),
                            List.of(incident("上海机房断电", in("华东", "上海"))),
                            null),
                    new Case(
                            "other-province-same-channel",
                            GMV,
                            List.of(drop("province = '江苏' AND channel = '直播'", 0.1)),
                            List.of(incident("上海直播设备故障", in("华东", "上海", "直播"))),
                            null),
                    new Case(
                            "other-area",
                            GMV,
                            List.of(drop("province = '广东'", 0.6)),
                            List.of(incident("上海系统升级回滚", in("华东", "上海"))),
                            null),
                    // 不能作为主要原因的其他情况
                    new Case(
                            "no-event",
                            GMV,
                            List.of(drop("province = '上海'", 0.6)),
                            List.of(),
                            null),
                    new Case(
                            "earlier-event",
                            GMV,
                            List.of(drop("province = '上海'", 0.6)),
                            List.of(
                                    event(
                                            "incident",
                                            "上海旧故障",
                                            -14,
                                            List.of("gmv"),
                                            in("华东", "上海"))),
                            null),
                    new Case(
                            "campaign",
                            GMV,
                            List.of(drop("province = '上海'", 0.6)),
                            List.of(event("campaign", "上海满减活动", 0, List.of("gmv"), in("华东", "上海"))),
                            null),
                    new Case(
                            "other-metric",
                            GMV,
                            List.of(drop("province = '上海'", 0.6)),
                            List.of(
                                    event(
                                            "incident",
                                            "上海盘点延误",
                                            0,
                                            List.of("refund_amount"),
                                            in("华东", "上海"))),
                            null),
                    new Case(
                            "increase",
                            "为什么上周GMV上涨了",
                            List.of(drop("province = '上海'", 1.6)),
                            List.of(incident("上海短时故障", in("华东", "上海"))),
                            null),
                    new Case(
                            "hidden-scope",
                            GMV,
                            List.of(drop("province = '上海'", 0.6)),
                            // 没有写明大区，受行权限约束的用户看不到整条事件
                            List.of(incident("未标大区的事件", Map.of("province", List.of("上海")))),
                            null));
}

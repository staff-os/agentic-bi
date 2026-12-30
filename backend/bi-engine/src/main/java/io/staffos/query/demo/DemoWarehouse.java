package io.staffos.query.demo;

import io.staffos.semantic.model.BusinessEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Builds the demo warehouse: 120 days of trade and inventory data ending the day before the anchor
 * date. The numbers are deterministic. One anomaly is planted for attribution demos: in the last
 * complete week, the live-stream channel in the East area drops to 30% from Tuesday to Thursday,
 * matching a recorded outage event.
 */
public final class DemoWarehouse {
    static final String[][] PROVINCES = {
        {"SH", "上海", "华东", "1.30"},
        {"ZJ", "浙江", "华东", "1.10"},
        {"JS", "江苏", "华东", "1.00"},
        {"GD", "广东", "华南", "1.25"},
        {"FJ", "福建", "华南", "0.60"},
        {"BJ", "北京", "华北", "1.05"},
        {"HE", "河北", "华北", "0.50"},
    };
    static final String[][] CHANNELS = {
        {"直播", "0.35"}, {"搜索", "0.25"}, {"推荐", "0.30"}, {"线下", "0.10"},
    };
    static final String[] CATEGORIES = {"服饰", "数码", "食品"};
    static final int DAYS = 120;
    static final int ARCHIVED_DAYS = 30;
    static final double BASE = 200_000;

    private DemoWarehouse() {}

    /** Creates tables and loads data into an empty database. */
    public static void load(DataSource dataSource, LocalDate anchor) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS fct_trade_di");
        jdbc.execute("DROP TABLE IF EXISTS fct_inventory_di");
        jdbc.execute("DROP TABLE IF EXISTS dim_region");
        jdbc.execute("DROP TABLE IF EXISTS fct_traffic_di");
        jdbc.execute("DROP TABLE IF EXISTS fct_traffic_his_di");
        jdbc.execute("DROP TABLE IF EXISTS dim_channel_group");
        jdbc.execute(
                "CREATE TABLE dim_region (region_code VARCHAR(8) PRIMARY KEY, province VARCHAR(32),"
                        + " area VARCHAR(32))");
        jdbc.execute(
                "CREATE TABLE fct_trade_di (dt DATE, region_code VARCHAR(8), channel VARCHAR(16),"
                    + " pay_amount DECIMAL(18,2), refund_amount DECIMAL(18,2), order_cnt INT,"
                    + " pay_user_cnt INT, visit_user_cnt INT, is_test_account INT, top_buyer_phone"
                    + " VARCHAR(16))");
        jdbc.execute(
                "CREATE TABLE fct_inventory_di (dt DATE, region_code VARCHAR(8), category"
                        + " VARCHAR(16), stock_qty INT)");
        // 演示仓库在源端声明计件单位，避免给所有使用相同物理列名的业务预设单位。
        jdbc.execute("COMMENT ON COLUMN fct_inventory_di.stock_qty IS '库存件数（件）'");
        List<Object[]> regions = new ArrayList<>();
        for (String[] p : PROVINCES) {
            regions.add(new Object[] {p[0], p[1], p[2]});
        }
        jdbc.batchUpdate("INSERT INTO dim_region VALUES (?, ?, ?)", regions);
        jdbc.batchUpdate(
                "INSERT INTO fct_trade_di VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                tradeRows(anchor));
        jdbc.batchUpdate("INSERT INTO fct_inventory_di VALUES (?, ?, ?, ?)", inventoryRows(anchor));
        loadModelingDemo(jdbc, anchor);
    }

    /**
     * Tables the YAML model does not cover, for modeling them in the UI: a traffic fact table with
     * column comments (one column holds phone numbers), the archive of the days before it, and a
     * channel lookup whose key repeats.
     */
    static void loadModelingDemo(JdbcTemplate jdbc, LocalDate anchor) {
        traffic(jdbc, "fct_traffic_di", "流量渠道日汇总事实表", trafficRows(anchor, DAYS, 1));
        traffic(
                jdbc,
                "fct_traffic_his_di",
                "流量渠道日汇总历史归档（用于演示按日期切换底表）",
                trafficRows(anchor, DAYS + ARCHIVED_DAYS, DAYS + 1));
        jdbc.execute(
                "CREATE TABLE dim_channel_group (channel VARCHAR(16), channel_group VARCHAR(16))");
        jdbc.execute("COMMENT ON TABLE dim_channel_group IS '渠道分组（直播重复出现，用于演示关联检查）'");
        jdbc.batchUpdate(
                "INSERT INTO dim_channel_group VALUES (?, ?)",
                List.of(
                        new Object[] {"直播", "内容"},
                        new Object[] {"直播", "直播电商"},
                        new Object[] {"搜索", "货架"},
                        new Object[] {"推荐", "货架"},
                        new Object[] {"线下", "门店"}));
    }

    private static void traffic(
            JdbcTemplate jdbc, String table, String remarks, List<Object[]> rows) {
        jdbc.execute(
                "CREATE TABLE "
                        + table
                        + " (dt DATE, region_code VARCHAR(8), channel VARCHAR(16), page_view"
                        + " BIGINT, visitor_cnt INT, bounce_cnt INT, visitor_phone VARCHAR(16))");
        jdbc.execute("COMMENT ON TABLE " + table + " IS '" + remarks + "'");
        String[][] comments = {
            {"dt", "统计日期"},
            {"region_code", "省份编码"},
            {"channel", "渠道"},
            {"page_view", "浏览量"},
            {"visitor_cnt", "访客数"},
            {"bounce_cnt", "跳出访客数"},
            {"visitor_phone", "最近访客手机号"},
        };
        for (String[] c : comments) {
            jdbc.execute("COMMENT ON COLUMN " + table + "." + c[0] + " IS '" + c[1] + "'");
        }
        jdbc.batchUpdate("INSERT INTO " + table + " VALUES (?, ?, ?, ?, ?, ?, ?)", rows);
    }

    /** Traffic from {@code first} days before the anchor to {@code last} days before it. */
    private static List<Object[]> trafficRows(LocalDate anchor, int first, int last) {
        List<Object[]> rows = new ArrayList<>();
        for (int d = first; d >= last; d--) {
            LocalDate day = anchor.minusDays(d);
            double weekday = day.getDayOfWeek().getValue() >= 6 ? 1.3 : 1.0;
            for (String[] p : PROVINCES) {
                for (String[] c : CHANNELS) {
                    long views =
                            Math.round(
                                    BASE
                                            / 20
                                            * Double.parseDouble(p[3])
                                            * Double.parseDouble(c[1])
                                            * weekday
                                            * (1 + noise(day, c[0], p[0]) * 0.05));
                    int visitors = (int) (views / 3);
                    int bounces = (int) Math.round(visitors * ("直播".equals(c[0]) ? 0.25 : 0.4));
                    rows.add(
                            new Object[] {
                                day,
                                p[0],
                                c[0],
                                views,
                                visitors,
                                bounces,
                                "1370000" + p[0].charAt(0) + "1" + (d % 10)
                            });
                }
            }
        }
        return rows;
    }

    /** The Monday of the last complete week before the anchor. */
    public static LocalDate lastWeekMonday(LocalDate anchor) {
        return anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
    }

    /** Business events that match the planted anomaly, plus one unrelated campaign. */
    public static List<BusinessEvent> events(LocalDate anchor) {
        LocalDate monday = lastWeekMonday(anchor);
        return List.of(
                new BusinessEvent(
                        "ev_live_outage",
                        "incident",
                        "直播推流平台故障，华东直播间大面积无法开播",
                        monday.plusDays(1),
                        monday.plusDays(3),
                        List.of("gmv", "order_cnt", "pay_cvr"),
                        Map.of("channel", List.of("直播"), "area", List.of("华东")),
                        "运维事故单 INC-2041",
                        0.9),
                new BusinessEvent(
                        "ev_south_campaign",
                        "campaign",
                        "华南推荐位满减活动",
                        monday.minusWeeks(2),
                        monday.minusWeeks(2).plusDays(2),
                        List.of("gmv"),
                        Map.of("channel", List.of("推荐"), "area", List.of("华南")),
                        "营销日历",
                        0.8));
    }

    static List<Object[]> tradeRows(LocalDate anchor) {
        LocalDate monday = lastWeekMonday(anchor);
        List<Object[]> rows = new ArrayList<>();
        for (int d = DAYS; d >= 1; d--) {
            LocalDate day = anchor.minusDays(d);
            double weekday = day.getDayOfWeek().getValue() >= 6 ? 1.25 : 1.0;
            for (String[] p : PROVINCES) {
                for (String[] c : CHANNELS) {
                    double amount =
                            BASE
                                    * Double.parseDouble(p[3])
                                    * Double.parseDouble(c[1])
                                    * weekday
                                    * (1 + noise(day, p[0], c[0]) * 0.05);
                    boolean outage =
                            "华东".equals(p[2])
                                    && "直播".equals(c[0])
                                    && !day.isBefore(monday.plusDays(1))
                                    && !day.isAfter(monday.plusDays(3));
                    if (outage) {
                        amount *= 0.3;
                    }
                    int orders = (int) Math.round(amount / 150);
                    int payers = (int) Math.round(orders * 0.9);
                    int visitors = orders * (outage ? 20 : 12);
                    rows.add(
                            new Object[] {
                                day,
                                p[0],
                                c[0],
                                money(amount),
                                money(amount * 0.03),
                                orders,
                                payers,
                                visitors,
                                0,
                                "1380000" + p[0].charAt(0) + "0" + (d % 10)
                            });
                }
                // One test-account row per province and day: excluded by the default calibers.
                rows.add(
                        new Object[] {
                            day, p[0], "推荐", money(1000), money(0), 5, 5, 10, 1, "13900000000"
                        });
            }
        }
        return rows;
    }

    static List<Object[]> inventoryRows(LocalDate anchor) {
        List<Object[]> rows = new ArrayList<>();
        for (int d = DAYS; d >= 1; d--) {
            LocalDate day = anchor.minusDays(d);
            for (String[] p : PROVINCES) {
                for (int k = 0; k < CATEGORIES.length; k++) {
                    int stock =
                            5000
                                    + 300 * k
                                    + (int) Math.round(400 * noise(day, p[0], CATEGORIES[k]));
                    rows.add(new Object[] {day, p[0], CATEGORIES[k], stock});
                }
            }
        }
        return rows;
    }

    private static BigDecimal money(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }

    /** Deterministic noise in [-1, 1]. */
    static double noise(LocalDate day, String a, String b) {
        int h = (day.toString() + "|" + a + "|" + b).hashCode();
        h ^= h >>> 16;
        h *= 0x45d9f3b;
        h ^= h >>> 16;
        return ((h & 0x7fffffff) % 2001) / 1000.0 - 1.0;
    }
}

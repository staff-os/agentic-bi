package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.query.DatasetPolicyTest.MapPolicies;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.RowCondition;
import io.staffos.query.acl.DatasetPolicy.RowRule;
import io.staffos.query.acl.DatasetPolicy.RuleMode;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.DatasetPolicy.Unmatched;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 随机生成行规则，逐行判断应当看到什么，与编译结果和 SQL 网关的实际取数对照。 */
class RowRuleComparisonTest {
    private static final int ROUNDS = 400;
    private static final List<String> CHANNELS = List.of("直播", "搜索", "推荐", "线下", "没有的渠道");
    private static final List<String> AREAS = List.of("华东", "华南", "华北");
    private static final Targets EVERYONE = new Targets(true, List.of(), List.of());

    private record Row(@Nullable String channel, String area, long orders) {
        @Nullable String value(String field) {
            return "channel".equals(field) ? channel : area;
        }
    }

    private final MapPolicies policies = new MapPolicies();
    private final QueryFixture f = new QueryFixture(policies, m -> m);
    private final Random random = new Random(20261223);

    private <T> T pick(List<T> from) {
        return from.get(random.nextInt(from.size()));
    }

    private RowCondition condition(boolean baseOnly) {
        boolean channel = baseOnly || random.nextInt(3) > 0;
        String field = channel ? "channel" : "area";
        boolean exclude = random.nextBoolean();
        if (random.nextInt(4) == 0) {
            return new RowCondition(field, null, pick(List.of("mine", "absent")), exclude);
        }
        List<String> values = new ArrayList<>();
        for (int i = random.nextInt(3); i >= 0; i--) {
            values.add(pick(channel ? CHANNELS : AREAS));
        }
        return new RowCondition(field, values, null, exclude);
    }

    private DatasetPolicy policy(boolean baseOnly) {
        List<RowRule> rules = new ArrayList<>();
        for (int i = random.nextInt(5); i > 0; i--) {
            List<RowCondition> conditions = new ArrayList<>();
            for (int j = random.nextInt(2); j >= 0; j--) {
                conditions.add(condition(baseOnly));
            }
            Targets targets =
                    pick(
                            List.of(
                                    EVERYONE,
                                    new Targets(false, List.of("u"), List.of()),
                                    new Targets(false, List.of(), List.of("g")),
                                    new Targets(false, List.of("other"), List.of())));
            rules.add(
                    new RowRule(
                            "r" + i,
                            "r" + i,
                            targets,
                            conditions,
                            pick(List.of(RuleMode.values()))));
        }
        Targets exempt =
                random.nextInt(12) == 0
                        ? new Targets(false, List.of("u"), List.of())
                        : Targets.NOBODY;
        return new DatasetPolicy(
                random.nextInt(12) > 0,
                pick(List.of(Unmatched.values())),
                exempt,
                rules,
                List.of());
    }

    /** 按文档的规则判断一行，不借助权限引擎。 */
    private static boolean visible(Row row, DatasetPolicy p, Scope scope) {
        if (!scope.attribute("area").contains(row.area())) {
            return false;
        }
        if (!p.rowsEnabled() || p.exempt().includes(scope)) {
            return true;
        }
        boolean targeted = false;
        boolean granted = false;
        for (RowRule r : p.rules()) {
            if (!r.targets().includes(scope)) {
                continue;
            }
            boolean holds = true;
            for (RowCondition c : r.conditions()) {
                String attribute = c.attribute();
                List<String> fixed = c.values();
                List<String> named =
                        attribute != null
                                ? scope.attribute(attribute)
                                : fixed == null ? List.of() : fixed;
                String value = row.value(c.field());
                holds &= !named.isEmpty() && value != null && named.contains(value) != c.excludes();
            }
            if (r.mode() == RuleMode.RESTRICT && !holds) {
                return false;
            }
            if (r.mode() == RuleMode.GRANT) {
                targeted = true;
                granted |= holds;
            }
        }
        return targeted ? granted : p.unmatched() == Unmatched.ALL;
    }

    private Map<String, Long> expected(List<Row> rows, DatasetPolicy p, Scope scope) {
        Map<String, Long> out = new TreeMap<>();
        rows.stream()
                .filter(r -> visible(r, p, scope))
                .forEach(r -> out.merge(String.valueOf(r.channel()), r.orders(), Long::sum));
        return out;
    }

    private static Map<String, Long> totals(List<Map<String, Object>> rows, String value) {
        Map<String, Long> out = new TreeMap<>();
        rows.forEach(r ->
                out.put(String.valueOf(r.get("channel")), ((Number) r.get(value)).longValue()));
        return out;
    }

    @Test
    void compiledQueriesAndTheGatewayShowExactlyTheRowsTheRulesAllow() {
        var jdbc = new JdbcTemplate(f.dataSource);
        // 渠道为空的行：不满足「属于」，也不满足「不属于」
        jdbc.update(
                "INSERT INTO fct_trade_di (dt, region_code, channel, order_cnt, is_test_account)"
                        + " SELECT DATE '2026-12-08', region_code, NULL, 7, 0 FROM dim_region");
        List<Row> rows =
                jdbc.query(
                        "SELECT f.channel, r.area, f.order_cnt FROM fct_trade_di f JOIN dim_region"
                                + " r ON f.region_code = r.region_code WHERE f.dt BETWEEN DATE"
                                + " '2026-12-07' AND DATE '2026-12-13' AND f.is_test_account = 0",
                        (rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getLong(3)));
        assertThat(rows).anyMatch(r -> r.channel() == null);
        int none = 0;
        int some = 0;
        for (int i = 0; i < ROUNDS; i++) {
            boolean baseOnly = i % 2 == 0;
            DatasetPolicy p = policy(baseOnly);
            policies.put("ds_trade", p);
            var scope =
                    new Scope(
                            "t1",
                            "w1",
                            "u",
                            Set.of("analyst"),
                            Map.of("area", List.of("华东", "华南"), "mine", List.of("直播", "华东")),
                            2,
                            Set.of("g"));
            Map<String, Long> expected = expected(rows, p, scope);
            var compiled =
                    f.service.execute(
                            Q.of(
                                    "{'metrics':['order_cnt'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}},'options':{'cache':'bypass'}}"),
                            scope);
            assertThat(totals(compiled.rows(), "order_cnt")).as("编译 %s", p).isEqualTo(expected);
            if (baseOnly) {
                var gateway =
                        f.gateway.execute(
                                "select channel, sum(order_cnt) n from fct_trade_di where dt"
                                        + " between date '2026-12-07' and date '2026-12-13' and"
                                        + " is_test_account = 0 group by channel",
                                "warehouse",
                                scope);
                assertThat(totals(gateway.rows(), "n")).as("网关 %s", p).isEqualTo(expected);
            }
            if (expected.isEmpty()) {
                none++;
            } else {
                some++;
            }
        }
        // 两类结果都要有足够样本，否则对照没有意义
        assertThat(none).isGreaterThan(40);
        assertThat(some).isGreaterThan(150);
    }
}

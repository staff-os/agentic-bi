package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.ColumnMask;
import io.staffos.query.acl.DatasetPolicy.RowCondition;
import io.staffos.query.acl.DatasetPolicy.RowRule;
import io.staffos.query.acl.DatasetPolicy.RuleMode;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.DatasetPolicy.Unmatched;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Dataset row rules and masked columns, end to end through the compiler and the SQL gateway. */
class DatasetPolicyTest {

    private static final String BY_CHANNEL =
            "{'metrics':['order_cnt'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}},'options':{'cache':'bypass'}}";

    /** Policies held in a map; every change bumps the revision. */
    static final class MapPolicies implements DatasetPolicies {
        final Map<String, DatasetPolicy> byDataset = new HashMap<>();
        long revision;

        void put(String dataset, DatasetPolicy p) {
            byDataset.put(dataset, p);
            revision++;
        }

        @Override
        public Optional<DatasetPolicy> find(String tenant, String dataset) {
            return Optional.ofNullable(byDataset.get(dataset));
        }

        @Override
        public long revision(String tenant) {
            return revision;
        }
    }

    /** The demo model with the trade dataset's channel field raised to sensitivity 2. */
    private static SemanticModel sensitiveChannel(SemanticModel m) {
        Dataset ds = m.dataset("ds_trade").orElseThrow();
        List<DatasetField> fields =
                ds.fields().stream()
                        .map(f ->
                                f.key().equals("channel")
                                        ? new DatasetField(
                                                f.key(),
                                                f.expr(),
                                                f.dataType(),
                                                f.semanticType(),
                                                2,
                                                f.dimension(),
                                                f.description())
                                        : f)
                        .toList();
        Dataset changed =
                new Dataset(
                        ds.key(),
                        ds.name(),
                        ds.domain(),
                        ds.type(),
                        ds.grain(),
                        ds.dataSource(),
                        ds.baseTable(),
                        ds.baseAlias(),
                        ds.joins(),
                        ds.timeField(),
                        ds.freshnessSla(),
                        fields,
                        ds.baseSql(),
                        null,
                        List.of());
        List<Dataset> datasets =
                m.datasets().stream().map(d -> d.key().equals("ds_trade") ? changed : d).toList();
        return m.toBuilder().datasets(datasets).build();
    }

    private MapPolicies policies;
    private QueryFixture f;

    @BeforeEach
    void setUp() {
        policies = new MapPolicies();
        f = new QueryFixture(policies, DatasetPolicyTest::sensitiveChannel);
    }

    private static Scope member(String user, Set<String> groups, Map<String, List<String>> attrs) {
        Map<String, List<String>> all = new HashMap<>(attrs);
        all.put("area", List.of("华东"));
        return new Scope("t1", "w1", user, Set.of("analyst"), all, 2, groups);
    }

    private static DatasetPolicy rows(Unmatched unmatched, Targets exempt, RowRule... rules) {
        return new DatasetPolicy(true, unmatched, exempt, List.of(rules), List.of());
    }

    private static RowRule rule(String id, Targets targets, RowCondition... conditions) {
        return new RowRule(id, id, targets, List.of(conditions));
    }

    private static Targets groups(String... ids) {
        return new Targets(false, List.of(), List.of(ids));
    }

    private static final Targets EVERYONE = new Targets(true, List.of(), List.of());

    private List<Object> channels(Scope s) {
        QueryResult r = f.service.execute(Q.of(BY_CHANNEL), s);
        return r.rows().stream().map(x -> x.get("channel")).toList();
    }

    @Test
    void evidenceRequiresFullScopeCoverageAndOneCompleteRuleBranch() {
        var m = f.semantics.current();
        var east = member("u", Set.of("team"), Map.of());
        var event = Map.of("area", List.of("华东"), "channel", List.of("直播"));
        assertThat(f.permissions.allowsEvent(m, "gmv", east, event)).isTrue();
        assertThat(f.permissions.allowsEvent(m, "gmv", east, Map.of("area", List.of("华东", "华南"))))
                .isFalse();
        assertThat(f.permissions.allowsEvent(m, "gmv", east, Map.of("channel", List.of("直播"))))
                .isFalse();
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.NONE,
                        Targets.NOBODY,
                        rule("a", groups("team"), new RowCondition("channel", List.of("搜索"), null)),
                        rule(
                                "b",
                                groups("team"),
                                new RowCondition("channel", List.of("直播"), null),
                                new RowCondition("area", List.of("华南"), null))));
        assertThat(f.permissions.allowsEvent(m, "gmv", east, event)).isFalse();
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.NONE,
                        Targets.NOBODY,
                        rule(
                                "a",
                                groups("team"),
                                new RowCondition("channel", List.of("直播"), null))));
        assertThat(f.permissions.allowsEvent(m, "gmv", east, event)).isTrue();
        assertThat(f.permissions.allowsEvent(m, "gmv", member("other", Set.of(), Map.of()), event))
                .isFalse();
    }

    private static RowRule restrict(String id, Targets targets, RowCondition... conditions) {
        return new RowRule(id, id, targets, List.of(conditions), RuleMode.RESTRICT);
    }

    private static RowCondition not(String field, String... values) {
        return new RowCondition(field, List.of(values), null, true);
    }

    @Test
    void excludingConditionsHideTheNamedValues() {
        policies.put(
                "ds_trade",
                rows(Unmatched.NONE, Targets.NOBODY, rule("x", EVERYONE, not("channel", "直播"))));
        Scope s = member("u", Set.of(), Map.of());
        assertThat(channels(s)).hasSize(3).doesNotContain("直播");
        assertThat(f.gateway.rewrite("select count(*) from fct_trade_di", "warehouse", s))
                .contains("NOT IN ('直播')");
        assertThat(f.service.execute(Q.of(BY_CHANNEL), s).lineage().rowFilters())
                .anyMatch(x -> x.endsWith(" ∉ {直播}"));
        // 用户没有对应属性时按看不到处理，不能当作没有限制
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.NONE,
                        Targets.NOBODY,
                        rule("x", EVERYONE, new RowCondition("channel", null, "hidden", true))));
        assertThat(channels(s)).isEmpty();
        assertThat(channels(member("v", Set.of(), Map.of("hidden", List.of("搜索")))))
                .hasSize(3)
                .doesNotContain("搜索");
    }

    @Test
    void restrictingRulesNarrowWhatTheOthersGrant() {
        RowRule live =
                rule("live", groups("g"), new RowCondition("channel", List.of("直播", "搜索"), null));
        RowRule noLive = restrict("no-live", EVERYONE, not("channel", "直播"));
        policies.put("ds_trade", rows(Unmatched.NONE, Targets.NOBODY, live, noLive));
        assertThat(channels(member("u", Set.of("g"), Map.of()))).containsExactly("搜索");
        // 只命中限制规则不算放行
        assertThat(channels(member("v", Set.of(), Map.of()))).isEmpty();
        policies.put("ds_trade", rows(Unmatched.ALL, Targets.NOBODY, live, noLive));
        assertThat(channels(member("v", Set.of(), Map.of()))).hasSize(3).doesNotContain("直播");
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.ALL,
                        Targets.NOBODY,
                        restrict(
                                "gone",
                                EVERYONE,
                                new RowCondition("no_such_field", List.of("x"), null))));
        assertThat(channels(member("v", Set.of(), Map.of()))).isEmpty();
    }

    @Test
    void eventsMustAvoidEveryExcludedValue() {
        var m = f.semantics.current();
        Scope s = member("u", Set.of(), Map.of());
        policies.put(
                "ds_trade",
                rows(Unmatched.ALL, Targets.NOBODY, restrict("x", EVERYONE, not("channel", "直播"))));
        var area = List.of("华东");
        assertThat(
                        f.permissions.allowsEvent(
                                m, "gmv", s, Map.of("area", area, "channel", List.of("搜索"))))
                .isTrue();
        assertThat(
                        f.permissions.allowsEvent(
                                m, "gmv", s, Map.of("area", area, "channel", List.of("搜索", "直播"))))
                .isFalse();
        // 没有写明渠道的事件可能涉及被排除的渠道
        assertThat(f.permissions.allowsEvent(m, "gmv", s, Map.of("area", area))).isFalse();
    }

    @Test
    void withoutRulesEveryChannelIsVisible() {
        assertThat(channels(member("u", Set.of(), Map.of()))).hasSize(4);
    }

    @Test
    void aRuleNarrowsTheRowsOfItsTargets() {
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.ALL,
                        Targets.NOBODY,
                        rule(
                                "live",
                                groups("g_live"),
                                new RowCondition("channel", List.of("直播"), null))));
        assertThat(channels(member("u", Set.of("g_live"), Map.of()))).containsExactly("直播");
        assertThat(channels(member("v", Set.of(), Map.of()))).hasSize(4);
    }

    @Test
    void unmatchedUsersSeeNothingByDefault() {
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.NONE,
                        Targets.NOBODY,
                        rule(
                                "live",
                                groups("g_live"),
                                new RowCondition("channel", List.of("直播"), null))));
        assertThat(channels(member("v", Set.of(), Map.of()))).isEmpty();
    }

    @Test
    void matchingRulesAreUnitedAndAttributesBindValues() {
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.NONE,
                        Targets.NOBODY,
                        rule(
                                "live",
                                groups("g_live"),
                                new RowCondition("channel", List.of("直播"), null)),
                        rule("own", EVERYONE, new RowCondition("channel", null, "channel"))));
        Scope both = member("u", Set.of("g_live"), Map.of("channel", List.of("搜索")));
        assertThat(channels(both)).containsExactlyInAnyOrder("直播", "搜索");
        Scope noAttr = member("v", Set.of(), Map.of());
        assertThat(channels(noAttr)).isEmpty();
    }

    @Test
    void conditionsOfOneRuleMustAllHold() {
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.NONE,
                        Targets.NOBODY,
                        rule(
                                "both",
                                EVERYONE,
                                new RowCondition("channel", List.of("直播", "搜索"), null),
                                new RowCondition("channel", List.of("搜索", "推荐"), null))));
        assertThat(channels(member("u", Set.of(), Map.of()))).containsExactly("搜索");
    }

    @Test
    void rulesOnMissingFieldsHoldForNobody() {
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.ALL,
                        Targets.NOBODY,
                        rule(
                                "gone",
                                EVERYONE,
                                new RowCondition("no_such_field", List.of("x"), null))));
        assertThat(channels(member("u", Set.of(), Map.of()))).isEmpty();
    }

    @Test
    void exemptUsersAdminsAndDisabledRulesAreNotRestricted() {
        DatasetPolicy p =
                rows(
                        Unmatched.NONE,
                        new Targets(false, List.of("boss"), List.of()),
                        rule(
                                "live",
                                groups("g_live"),
                                new RowCondition("channel", List.of("直播"), null)));
        policies.put("ds_trade", p);
        assertThat(channels(member("boss", Set.of(), Map.of()))).hasSize(4);
        assertThat(channels(DemoModel.admin("root"))).hasSize(4);
        policies.put(
                "ds_trade",
                new DatasetPolicy(false, p.unmatched(), p.exempt(), p.rules(), List.of()));
        assertThat(channels(member("v", Set.of(), Map.of()))).hasSize(4);
    }

    @Test
    void theGlobalAreaPolicyStillApplies() {
        policies.put("ds_trade", rows(Unmatched.ALL, Targets.NOBODY));
        String q =
                "{'metrics':['order_cnt'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}},'options':{'cache':'bypass'}}";
        List<Object> areas =
                f.service.execute(Q.of(q), member("u", Set.of(), Map.of())).rows().stream()
                        .map(x -> x.get("area"))
                        .toList();
        assertThat(areas).containsExactly("华东");
    }

    @Test
    void theFingerprintFollowsTheRevision() {
        Scope s = member("u", Set.of(), Map.of());
        String before = f.service.compile(Q.of(BY_CHANNEL), s).aclFingerprint();
        policies.put("ds_trade", rows(Unmatched.ALL, Targets.NOBODY));
        assertThat(f.service.compile(Q.of(BY_CHANNEL), s).aclFingerprint()).isNotEqualTo(before);
    }

    @Test
    void fieldsAboveClearanceAreDeniedUnlessMasked() {
        Scope low = DemoModel.analyst("e", "华东");
        assertThatThrownBy(() -> channels(low))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
        policies.put(
                "ds_trade",
                new DatasetPolicy(
                        false,
                        Unmatched.NONE,
                        Targets.NOBODY,
                        List.of(),
                        List.of(new ColumnMask("channel", MaskPattern.FIRST_CHAR))));
        assertThat(channels(low)).hasSize(4).allMatch(v -> String.valueOf(v).matches(".\\*"));
        assertThat(channels(member("u", Set.of(), Map.of()))).contains("直播");
    }

    private static DatasetPolicy channelsAs(MaskPattern mask) {
        return new DatasetPolicy(
                false,
                Unmatched.NONE,
                Targets.NOBODY,
                List.of(),
                List.of(new ColumnMask("channel", mask)));
    }

    /** 退款额改由另一份同结构的数据集 ds_refund 计算，用来在一条查询里跨两个数据集。 */
    private static SemanticModel refundsApart(SemanticModel m) {
        SemanticModel base = sensitiveChannel(m);
        Dataset ds = base.dataset("ds_trade").orElseThrow();
        MetricCaliber c = base.caliber("refund_amount@v1").orElseThrow();
        return base.toBuilder()
                .putDataset(
                        new Dataset(
                                "ds_refund",
                                "退款",
                                ds.domain(),
                                ds.type(),
                                ds.grain(),
                                ds.dataSource(),
                                ds.baseTable(),
                                ds.baseAlias(),
                                ds.joins(),
                                ds.timeField(),
                                ds.freshnessSla(),
                                ds.fields(),
                                ds.baseSql(),
                                null,
                                List.of()))
                .putCaliber(
                        new MetricCaliber(
                                c.id(),
                                c.metric(),
                                c.version(),
                                "ds_refund",
                                c.aggregation(),
                                c.numerator(),
                                c.denominator(),
                                c.filters(),
                                c.timeField(),
                                c.additivity(),
                                c.scenario(),
                                c.effectiveFrom(),
                                c.effectiveTo(),
                                c.status(),
                                c.approver(),
                                c.expression(),
                                c.replaces(),
                                null,
                                null))
                .build();
    }

    @Test
    void aQueryOverTwoDatasetsUsesTheStricterMask() {
        QueryFixture two = new QueryFixture(policies, DatasetPolicyTest::refundsApart);
        Scope low = DemoModel.analyst("e", "华东");
        policies.put("ds_trade", channelsAs(MaskPattern.FIRST_CHAR));
        policies.put("ds_refund", channelsAs(MaskPattern.FULL));
        for (String metrics :
                List.of("'order_cnt','refund_amount'", "'refund_amount','order_cnt'")) {
            String query = BY_CHANNEL.replace("'order_cnt'", metrics);
            assertThat(two.service.execute(Q.of(query), low).rows())
                    .as(metrics)
                    .hasSize(4)
                    .allMatch(r -> MaskPattern.FULL_MASK.equals(r.get("channel")));
        }
        // 两种方式保留的字符不同，按任何一种显示都会多露出另一边遮住的字符。
        policies.put("ds_refund", channelsAs(MaskPattern.KEEP_ENDS));
        String query = BY_CHANNEL.replace("'order_cnt'", "'order_cnt','refund_amount'");
        assertThat(two.service.execute(Q.of(query), low).rows())
                .allMatch(r -> MaskPattern.FULL_MASK.equals(r.get("channel")));
    }

    @Test
    void maskedFieldsCannotBeFilteredOrSorted() {
        policies.put(
                "ds_trade",
                new DatasetPolicy(
                        false,
                        Unmatched.NONE,
                        Targets.NOBODY,
                        List.of(),
                        List.of(new ColumnMask("channel", MaskPattern.FULL))));
        Scope low = DemoModel.analyst("e", "华东");
        String filtered =
                "{'metrics':['order_cnt'],'filters':{'field':'channel','op':'eq','value':'直播'},'time':{'range':{'relative':'last_week'}}}";
        assertThatThrownBy(() -> f.service.execute(Q.of(filtered), low))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("已脱敏");
        String sorted =
                "{'metrics':['order_cnt'],'dimensions':['channel'],'order_by':[{'field':'channel'}],'time':{'range':{'relative':'last_week'}}}";
        assertThatThrownBy(() -> f.service.execute(Q.of(sorted), low))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("已脱敏");
    }

    @Test
    void theGatewayPushesRulesOnBaseColumnsAndRefusesOthers() {
        Scope s = member("u", Set.of("g_live"), Map.of());
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.NONE,
                        Targets.NOBODY,
                        rule(
                                "live",
                                groups("g_live"),
                                new RowCondition("channel", List.of("直播"), null))));
        String sql = f.gateway.rewrite("select count(*) from fct_trade_di", "warehouse", s);
        assertThat(sql).contains("\"channel\" IN ('直播')");
        policies.put(
                "ds_trade",
                rows(
                        Unmatched.NONE,
                        Targets.NOBODY,
                        rule("area", EVERYONE, new RowCondition("area", List.of("华东"), null))));
        assertThatThrownBy(() ->
                        f.gateway.rewrite("select count(*) from fct_trade_di", "warehouse", s))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("row permissions");
        assertThat(f.gateway.rewrite("select count(*) from dim_region", "warehouse", s))
                .doesNotContain("1 = 0");
    }
}

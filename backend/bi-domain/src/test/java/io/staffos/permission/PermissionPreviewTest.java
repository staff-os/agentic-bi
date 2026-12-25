package io.staffos.permission;

import static io.staffos.permission.PermissionFixture.ROOT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.mask.MaskPattern;
import io.staffos.datasource.TablePreview;
import io.staffos.permission.PermissionPreview.ColumnExplanation;
import io.staffos.permission.PermissionPreview.PermissionExplanation;
import io.staffos.permission.PermissionPreview.PreviewRequest;
import io.staffos.permission.PermissionPreview.RowExplanation;
import io.staffos.permission.PermissionService.GroupInput;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.ColumnMask;
import io.staffos.query.acl.DatasetPolicy.RowCondition;
import io.staffos.query.acl.DatasetPolicy.RowRule;
import io.staffos.query.acl.DatasetPolicy.RuleMode;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.DatasetPolicy.Unmatched;
import io.staffos.query.result.QueryResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PermissionPreviewTest {
    private final PermissionFixture fx = new PermissionFixture();

    @AfterEach
    void close() {
        fx.close();
    }

    private static List<String> texts(PermissionExplanation e) {
        return e.rows().stream().map(RowExplanation::text).toList();
    }

    private static ColumnExplanation column(PermissionExplanation e, String field) {
        return e.columns().stream().filter(c -> c.field().equals(field)).findFirst().orElseThrow();
    }

    private void policy(Unmatched unmatched, Targets exempt, RowRule... rules) {
        long version = fx.service.dataset(ROOT, "ds_trade").version();
        fx.service.savePolicy(
                ROOT,
                "ds_trade",
                version,
                new DatasetPolicy(
                        true,
                        unmatched,
                        exempt,
                        List.of(rules),
                        List.of(new ColumnMask("top_buyer_phone", MaskPattern.KEEP_ENDS))));
    }

    @Test
    void explainsGlobalPoliciesAndColumns() {
        PermissionExplanation e = fx.preview.explain(ROOT, "bob", "ds_trade");
        assertThat(e.datasetName()).isEqualTo("交易渠道日汇总");
        assertThat(texts(e)).containsExactly("全局策略：大区 属于 华南", "数据集未开启行权限");
        assertThat(column(e, "pay_amount").access()).isEqualTo("visible");
        assertThat(column(e, "top_buyer_phone").access()).isEqualTo("denied");
        assertThat(fx.preview.explain(ROOT, "root", "ds_trade").rows())
                .extracting(RowExplanation::kind)
                .containsExactly("admin");
    }

    @Test
    void explainsMatchedRulesMasksExemptionsAndMisses() {
        UserGroup live =
                fx.service.createGroup(
                        ROOT, new GroupInput("直播运营", null, List.of("alice"), Map.of(), null));
        policy(
                Unmatched.NONE,
                new Targets(false, List.of("sam"), List.of()),
                new RowRule(
                        "",
                        "直播组看直播",
                        new Targets(false, List.of(), List.of(live.id())),
                        List.of(new RowCondition("channel", List.of("直播"), null))),
                new RowRule(
                        "",
                        "按渠道属性",
                        new Targets(true, List.of(), List.of()),
                        List.of(new RowCondition("channel", null, "channel"))),
                new RowRule(
                        "",
                        "点名",
                        new Targets(false, List.of("alice"), List.of()),
                        List.of(
                                new RowCondition("area", List.of("华东"), null),
                                new RowCondition("channel", List.of("搜索"), null))));
        PermissionExplanation alice = fx.preview.explain(ROOT, "alice", "ds_trade");
        assertThat(texts(alice))
                .contains(
                        "命中规则「直播组看直播」（用户组 直播运营）：渠道 属于 直播",
                        "命中规则「按渠道属性」（适用全员）：渠道 等于用户属性 channel，但该用户没有这个属性，此规则不生效",
                        "命中规则「点名」（点名适用）：大区 属于 华东，并且 渠道 属于 搜索",
                        "命中多条规则，看到的是各规则数据的并集");
        assertThat(column(alice, "top_buyer_phone").access()).isEqualTo("masked");
        assertThat(column(alice, "pay_amount").access()).isEqualTo("visible");
        assertThat(texts(fx.preview.explain(ROOT, "sam", "ds_trade"))).contains("在白名单中，不受数据集行权限限制");
        fx.service.saveGrant(ROOT, "sam", new PermissionService.GrantInput(Map.of(), 1));
        assertThat(column(fx.preview.explain(ROOT, "sam", "ds_trade"), "top_buyer_phone"))
                .satisfies(c -> {
                    assertThat(c.access()).isEqualTo("masked");
                    assertThat(c.mask()).isEqualTo("保留前3后4");
                });
    }

    @Test
    void explainsRestrictingRulesAndExclusions() {
        var all = new Targets(true, List.of(), List.of());
        policy(
                Unmatched.ALL,
                Targets.NOBODY,
                new RowRule(
                        "",
                        "不看直播",
                        all,
                        List.of(new RowCondition("channel", List.of("直播"), null, true)),
                        RuleMode.RESTRICT),
                new RowRule(
                        "",
                        "按属性排除",
                        all,
                        List.of(new RowCondition("channel", null, "hidden", true)),
                        RuleMode.RESTRICT));
        assertThat(texts(fx.preview.explain(ROOT, "bob", "ds_trade")))
                .contains(
                        "没有命中放行规则：看到全部数据",
                        "命中限制规则「不看直播」（适用全员）：渠道 不属于 直播",
                        "命中限制规则「按属性排除」（适用全员）：渠道 不等于用户属性 hidden，但该用户没有这个属性，因此看不到数据",
                        "限制规则在以上范围内逐条收窄，必须全部满足");
        // 预览和保存后的规则一致：排除和限制都不能在保存时丢失
        var saved = fx.service.dataset(ROOT, "ds_trade").policy().rules().get(0);
        assertThat(saved.mode()).isEqualTo(RuleMode.RESTRICT);
        assertThat(saved.conditions().get(0).excludes()).isTrue();
    }

    @Test
    void explainsUsersNoRuleTargets() {
        policy(
                Unmatched.NONE,
                Targets.NOBODY,
                new RowRule(
                        "",
                        "x",
                        new Targets(false, List.of("alice"), List.of()),
                        List.of(new RowCondition("channel", List.of("直播"), null))));
        assertThat(texts(fx.preview.explain(ROOT, "bob", "ds_trade"))).contains("没有命中任何规则：看不到数据");
        policy(
                Unmatched.ALL,
                Targets.NOBODY,
                new RowRule(
                        "",
                        "x",
                        new Targets(false, List.of("alice"), List.of()),
                        List.of(new RowCondition("channel", List.of("直播"), null))));
        assertThat(texts(fx.preview.explain(ROOT, "bob", "ds_trade"))).contains("没有命中任何规则：看到全部数据");
    }

    @Test
    void queriesAsTheUser() {
        QueryResult r =
                fx.preview.query(ROOT, new PreviewRequest("bob", "ds_trade", "gmv", "area"));
        assertThat(r.rows()).extracting(row -> row.get("area")).containsExactly("华南");
        QueryResult total =
                fx.preview.query(ROOT, new PreviewRequest("alice", "ds_trade", "order_cnt", ""));
        assertThat(total.rows()).hasSize(1);
        assertThatThrownBy(() ->
                        fx.preview.query(
                                ROOT, new PreviewRequest("bob", "ds_trade", "stock_qty", null)))
                .hasMessageContaining("不是基于这个数据集");
        assertThatThrownBy(() ->
                        fx.preview.query(
                                ROOT, new PreviewRequest("bob", "ds_trade", "gmv", "category")))
                .hasMessageContaining("没有维度");
        assertThatThrownBy(() ->
                        fx.preview.query(ROOT, new PreviewRequest("bob", "ds_trade", null, null)))
                .hasMessageContaining("请选择指标");
        assertThatThrownBy(() ->
                        fx.preview.query(
                                ROOT, new PreviewRequest("nobody", "ds_trade", "gmv", null)))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
        assertThatThrownBy(() ->
                        fx.preview.query(
                                PermissionFixture.ALICE,
                                new PreviewRequest("bob", "ds_trade", "gmv", null)))
                .hasMessageContaining("管理员");
    }

    @Test
    void rowsAsTheUserAreFilteredAndMasked() {
        fx.service.saveGrant(ROOT, "alice", new PermissionService.GrantInput(Map.of(), null));
        policy(Unmatched.ALL, Targets.NOBODY);
        TablePreview p = fx.preview.rows(ROOT, new PreviewRequest("alice", "ds_trade", null, null));
        int area = p.columns().indexOf("area");
        int phone = p.columns().indexOf("top_buyer_phone");
        assertThat(p.rows()).isNotEmpty().allMatch(row -> "华东".equals(row.get(area)));
        assertThat(p.rows())
                .allMatch(row ->
                        row.get(phone) == null
                                || String.valueOf(row.get(phone)).matches(".{3}\\*+.{4}"));
        assertThatThrownBy(() ->
                        fx.preview.rows(ROOT, new PreviewRequest("alice", "nope", null, null)))
                .hasMessageContaining("nope");
    }
}

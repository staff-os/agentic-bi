package io.staffos.permission;

import static io.staffos.permission.PermissionFixture.ALICE;
import static io.staffos.permission.PermissionFixture.BOB;
import static io.staffos.permission.PermissionFixture.ROOT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.permission.PermissionService.GrantInput;
import io.staffos.permission.PermissionService.GroupInput;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.ColumnMask;
import io.staffos.query.acl.DatasetPolicy.RowCondition;
import io.staffos.query.acl.DatasetPolicy.RowRule;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.DatasetPolicy.Unmatched;
import io.staffos.query.protocol.QueryParser;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PermissionServiceTest {
    private final PermissionFixture fx = new PermissionFixture();

    @AfterEach
    void close() {
        fx.close();
    }

    private static void fails(ThrowingCallable call, ErrorCode code, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(BiException.class)
                .hasMessageContaining(message)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(code);
    }

    private List<Object> column(Scope who, String dim) {
        String json =
                "{\"version\":\"semq/v1\",\"metrics\":[\"order_cnt\"],\"dimensions\":[\""
                        + dim
                        + "\"],\"time\":{\"range\":{\"relative\":\"last_week\"}}}";
        return fx
                .queries
                .execute(new QueryParser().parse(json), fx.directory.resolve(who))
                .rows()
                .stream()
                .map(r -> r.get(dim))
                .toList();
    }

    private UserGroup group(String name, List<String> members, Map<String, List<String>> attrs) {
        return fx.service.createGroup(ROOT, new GroupInput(name, null, members, attrs, null));
    }

    @Test
    void temporaryAccessEndsByTheClockAlone() {
        var root = group("华南支援", List.of(), Map.of("area", List.of("华南")));
        var child =
                fx.service.createGroup(
                        ROOT, new GroupInput("支援一队", null, List.of(), Map.of(), null, root.id()));
        var before = fx.directory.resolve(ALICE);
        assertThat(column(ALICE, "area")).containsExactly("华东");
        var granted = fx.service.grantTemporary(ROOT, child.id(), "alice", 7);
        assertThat(granted.endsAt()).isEqualTo(fx.clock.now.plus(Duration.ofDays(7)));
        // 上级部门的属性随临时加入的下级部门一起生效
        assertThat(column(ALICE, "area")).containsExactlyInAnyOrder("华东", "华南");
        assertThat(fx.service.user(ROOT, "alice").temporary()).containsExactly(granted);

        fx.clock.now = granted.endsAt().minusMillis(1);
        assertThat(column(ALICE, "area")).containsExactlyInAnyOrder("华东", "华南");
        // 不重新读取存储，只有时间走到到期时刻
        int reads = fx.store.revisionReads;
        fx.clock.now = granted.endsAt();
        assertThat(fx.directory.resolve(ALICE).permissionFingerprint())
                .isEqualTo(before.permissionFingerprint());
        assertThat(fx.store.revisionReads).isEqualTo(reads);
        assertThat(column(ALICE, "area")).containsExactly("华东");
        assertThat(fx.service.user(ROOT, "alice").temporary()).isEmpty();
    }

    @Test
    void renewalExtendsFromTheCurrentEndAndRevocationIsImmediate() {
        var g = group("华南支援", List.of(), Map.of("area", List.of("华南")));
        var first = fx.service.grantTemporary(ROOT, g.id(), "alice", 7);
        fx.clock.now = fx.clock.now.plus(Duration.ofDays(5));
        var renewed = fx.service.grantTemporary(ROOT, g.id(), "alice", 30);
        assertThat(renewed.startsAt()).isEqualTo(first.startsAt());
        assertThat(renewed.endsAt()).isEqualTo(first.endsAt().plus(Duration.ofDays(30)));
        fails(
                () -> fx.service.grantTemporary(ROOT, g.id(), "alice", 365),
                ErrorCode.INVALID_REQUEST,
                "365 天以后");
        fails(
                () -> fx.service.grantTemporary(ROOT, g.id(), "alice", 0),
                ErrorCode.INVALID_REQUEST,
                "1 到 365 天");
        fails(
                () -> fx.service.grantTemporary(ALICE, g.id(), "alice", 7),
                ErrorCode.PERMISSION_DENIED,
                "管理员");
        fx.service.revokeTemporary(ROOT, g.id(), "alice");
        assertThat(fx.directory.resolve(ALICE).groups()).isEmpty();
        fails(() -> fx.service.revokeTemporary(ROOT, g.id(), "alice"), ErrorCode.NOT_FOUND, "已收回");
    }

    private static DatasetPolicy rules(Unmatched unmatched, RowRule... rules) {
        return new DatasetPolicy(true, unmatched, Targets.NOBODY, List.of(rules), List.of());
    }

    private static RowRule rule(String name, Targets t, RowCondition... c) {
        return new RowRule("", name, t, List.of(c));
    }

    private static Targets groups(String... ids) {
        return new Targets(false, List.of(), List.of(ids));
    }

    @Test
    void onlyAdministratorsManagePermissions() {
        fails(() -> fx.service.datasets(ALICE), ErrorCode.PERMISSION_DENIED, "管理员");
        fails(() -> fx.service.groups(ALICE), ErrorCode.PERMISSION_DENIED, "管理员");
        fails(() -> fx.service.users(ALICE), ErrorCode.PERMISSION_DENIED, "管理员");
        fails(
                () -> fx.service.savePolicy(ALICE, "ds_trade", 0, DatasetPolicy.OPEN),
                ErrorCode.PERMISSION_DENIED,
                "管理员");
    }

    @Test
    void groupsAddAttributeValuesAndClearance() {
        assertThat(column(ALICE, "area")).containsExactly("华东");
        UserGroup g = group("华南支援", List.of("alice"), Map.of("area", List.of("华南")));
        assertThat(column(ALICE, "area")).containsExactlyInAnyOrder("华东", "华南");
        Scope eff = fx.directory.resolve(ALICE);
        assertThat(eff.inGroup(g.id())).isTrue();
        assertThat(eff.attribute("area")).containsExactly("华东", "华南");

        fx.service.updateGroup(
                ROOT, g.id(), 1, new GroupInput("华南支援", "支援", List.of("alice"), Map.of(), 2));
        Scope after = fx.directory.resolve(ALICE);
        assertThat(after.attribute("area")).containsExactly("华东");
        assertThat(after.clearance()).isEqualTo(2);
        assertThat(fx.service.groups(ROOT))
                .singleElement()
                .extracting(UserGroup::version)
                .isEqualTo(2L);

        PermissionService.PermissionUser view = fx.service.user(ROOT, "alice");
        assertThat(view.identityClearance()).isEqualTo(1);
        assertThat(view.clearance()).isEqualTo(2);
        assertThat(view.groups()).containsExactly(g.id());
        assertThat(fx.service.users(ROOT)).hasSize(4);
    }

    @Test
    void groupsAreChecked() {
        group("直播运营", List.of(), Map.of());
        fails(() -> group(" ", List.of(), Map.of()), ErrorCode.INVALID_REQUEST, "用户组名称");
        fails(() -> group("直播运营", List.of(), Map.of()), ErrorCode.INVALID_REQUEST, "同名");
        fails(() -> group("x", List.of("nobody"), Map.of()), ErrorCode.INVALID_REQUEST, "nobody");
        fails(
                () -> group("y", List.of(), Map.of("bad name", List.of("v"))),
                ErrorCode.INVALID_REQUEST,
                "属性名");
        fails(
                () -> fx.service.createGroup(ROOT, new GroupInput("z", null, null, null, 5)),
                ErrorCode.INVALID_REQUEST,
                "密级");
        fails(
                () ->
                        fx.service.createGroup(
                                ROOT, new GroupInput("z", "长".repeat(201), null, null, null)),
                ErrorCode.INVALID_REQUEST,
                "说明");
        fails(
                () ->
                        fx.service.updateGroup(
                                ROOT, "nope", 1, new GroupInput("q", null, null, null, null)),
                ErrorCode.NOT_FOUND,
                "不存在");
    }

    @Test
    void calculatedFieldsCannotFilterRows() {
        var column =
                new io.staffos.semantic.model.Dataset.DatasetField(
                        "channel",
                        "f.channel",
                        "VARCHAR",
                        io.staffos.semantic.model.Enums.SemanticType.DIMENSION,
                        0,
                        "channel",
                        "渠道");
        var calculated =
                new io.staffos.semantic.model.Dataset.DatasetField(
                        "channel_cat",
                        "CASE WHEN f.channel IN ('直播') THEN '内容' ELSE '其他' END",
                        "VARCHAR",
                        io.staffos.semantic.model.Enums.SemanticType.DIMENSION,
                        0,
                        "channel_cat",
                        "渠道大类",
                        List.of("f"));
        assertThat(PermissionRules.filterable(column)).isTrue();
        assertThat(PermissionRules.filterable(calculated)).isFalse();
    }

    @Test
    void staleVersionsAreRejected() {
        UserGroup g = group("a", List.of(), Map.of());
        fails(
                () ->
                        fx.service.updateGroup(
                                ROOT, g.id(), 7, new GroupInput("a", null, null, null, null)),
                ErrorCode.CONFLICT,
                "已被他人修改");
        fx.service.savePolicy(ROOT, "ds_trade", 0, DatasetPolicy.OPEN);
        fails(
                () -> fx.service.savePolicy(ROOT, "ds_trade", 0, DatasetPolicy.OPEN),
                ErrorCode.CONFLICT,
                "已被他人修改");
    }

    @Test
    void groupsInUseCannotBeDeleted() {
        UserGroup g = group("直播运营", List.of("alice"), Map.of());
        fx.service.savePolicy(
                ROOT,
                "ds_trade",
                0,
                new DatasetPolicy(
                        true,
                        Unmatched.ALL,
                        groups(g.id()),
                        List.of(
                                rule(
                                        "直播",
                                        groups(g.id()),
                                        new RowCondition("channel", List.of("直播"), null))),
                        List.of()));
        fails(() -> fx.service.deleteGroup(ROOT, g.id()), ErrorCode.CONFLICT, "规则「直播」");
        fx.service.savePolicy(ROOT, "ds_trade", 1, DatasetPolicy.OPEN);
        assertThat(fx.service.deleteGroup(ROOT, g.id()).name()).isEqualTo("直播运营");
        assertThat(fx.service.groups(ROOT)).isEmpty();
    }

    @Test
    void personalGrantsAddToTheIdentityAndEmptyOnesAreRemoved() {
        PermissionService.PermissionUser u =
                fx.service.saveGrant(ROOT, "bob", new GrantInput(Map.of("area", List.of("华北")), 2));
        assertThat(u.attrs().get("area")).containsExactly("华南", "华北");
        assertThat(u.grantClearance()).isEqualTo(2);
        assertThat(column(BOB, "area")).containsExactlyInAnyOrder("华南", "华北");
        u = fx.service.saveGrant(ROOT, "bob", new GrantInput(Map.of(), null));
        assertThat(u.grantAttrs()).isEmpty();
        assertThat(column(BOB, "area")).containsExactly("华南");
        fails(
                () -> fx.service.saveGrant(ROOT, "nobody", new GrantInput(null, null)),
                ErrorCode.NOT_FOUND,
                "nobody");
    }

    @Test
    void datasetRulesApplyAtOnceAndGetIds() {
        UserGroup live = group("直播运营", List.of("alice"), Map.of());
        PolicyRecord saved =
                fx.service.savePolicy(
                        ROOT,
                        "ds_trade",
                        0,
                        rules(
                                Unmatched.NONE,
                                rule(
                                        "直播",
                                        groups(live.id()),
                                        new RowCondition("channel", List.of(" 直播 ", "直播"), null)),
                                rule(
                                        "按渠道属性",
                                        new Targets(true, List.of(), List.of()),
                                        new RowCondition("channel", null, "channel"))));
        assertThat(saved.version()).isEqualTo(1);
        assertThat(saved.policy().rules()).extracting(RowRule::id).containsExactly("r1", "r2");
        assertThat(saved.policy().rules().get(0).conditions().get(0).values())
                .containsExactly("直播");
        assertThat(column(ALICE, "channel")).containsExactly("直播");
        assertThat(column(BOB, "channel")).isEmpty();
        fx.service.saveGrant(ROOT, "bob", new GrantInput(Map.of("channel", List.of("搜索")), null));
        assertThat(column(BOB, "channel")).containsExactly("搜索");
        assertThat(fx.store.revision(PermissionFixture.TENANT)).isEqualTo(3);
    }

    @Test
    void policiesAreChecked() {
        RowCondition live = new RowCondition("channel", List.of("直播"), null);
        Targets all = new Targets(true, List.of(), List.of());
        fails(
                () -> fx.service.savePolicy(ROOT, "ds_trade", 0, null),
                ErrorCode.INVALID_REQUEST,
                "缺少");
        fails(
                () -> fx.service.savePolicy(ROOT, "nope", 0, DatasetPolicy.OPEN),
                ErrorCode.NOT_FOUND,
                "nope");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT,
                                "ds_trade",
                                0,
                                rules(Unmatched.NONE, rule("x", Targets.NOBODY, live))),
                ErrorCode.INVALID_REQUEST,
                "没有适用对象");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT, "ds_trade", 0, rules(Unmatched.NONE, rule("x", all))),
                ErrorCode.INVALID_REQUEST,
                "至少要有一个条件");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT,
                                "ds_trade",
                                0,
                                rules(
                                        Unmatched.NONE,
                                        rule(
                                                "x",
                                                all,
                                                new RowCondition(
                                                        "pay_amount", List.of("1"), null)))),
                ErrorCode.INVALID_REQUEST,
                "度量或时间");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT,
                                "ds_trade",
                                0,
                                rules(
                                        Unmatched.NONE,
                                        rule(
                                                "x",
                                                all,
                                                new RowCondition(
                                                        "channel", List.of("a"), "channel")))),
                ErrorCode.INVALID_REQUEST,
                "要么填固定值");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT,
                                "ds_trade",
                                0,
                                rules(
                                        Unmatched.NONE,
                                        rule(
                                                "x",
                                                all,
                                                new RowCondition("channel", List.of(" "), null)))),
                ErrorCode.INVALID_REQUEST,
                "没有取值");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT,
                                "ds_trade",
                                0,
                                rules(Unmatched.NONE, rule("x", groups("g?"), live))),
                ErrorCode.INVALID_REQUEST,
                "用户组不存在");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT,
                                "ds_trade",
                                0,
                                masks(new ColumnMask("pay_amount", MaskPattern.FULL))),
                ErrorCode.INVALID_REQUEST,
                "只能禁止查看");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT,
                                "ds_trade",
                                0,
                                masks(new ColumnMask("channel", MaskPattern.FULL))),
                ErrorCode.INVALID_REQUEST,
                "无需脱敏");
        fails(
                () ->
                        fx.service.savePolicy(
                                ROOT,
                                "ds_trade",
                                0,
                                masks(new ColumnMask("nope", MaskPattern.FULL))),
                ErrorCode.INVALID_REQUEST,
                "没有字段");
    }

    private static DatasetPolicy masks(ColumnMask... m) {
        return new DatasetPolicy(false, Unmatched.NONE, Targets.NOBODY, List.of(), List.of(m));
    }

    @Test
    void datasetsListTheirPermissionsAndSettings() {
        fx.service.savePolicy(
                ROOT,
                "ds_trade",
                0,
                masks(new ColumnMask("top_buyer_phone", MaskPattern.KEEP_ENDS)));
        assertThat(fx.service.datasets(ROOT))
                .filteredOn(d -> d.key().equals("ds_trade"))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.masked()).isEqualTo(1);
                    assertThat(d.rowsEnabled()).isFalse();
                    assertThat(d.updatedBy()).isEqualTo("root");
                });
        PermissionService.DatasetPermissions s = fx.service.dataset(ROOT, "ds_trade");
        assertThat(s.version()).isEqualTo(1);
        assertThat(s.global())
                .singleElement()
                .satisfies(g -> {
                    assertThat(g.label()).isEqualTo("大区");
                    assertThat(g.field()).isEqualTo("area");
                });
        assertThat(s.fields())
                .filteredOn(f -> f.key().equals("area"))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.filterable()).isTrue();
                    assertThat(f.values()).contains("华东");
                });
        assertThat(s.fields())
                .filteredOn(f -> f.key().equals("top_buyer_phone"))
                .singleElement()
                .satisfies(f -> assertThat(f.maskable()).isTrue());
        assertThat(s.metrics()).extracting(PermissionService.MetricOption::key).contains("gmv");
        assertThat(s.attributes()).contains("area");
        fails(() -> fx.service.dataset(ROOT, "nope"), ErrorCode.NOT_FOUND, "nope");
    }

    private static GroupInput synced(String name, List<String> external) {
        return new GroupInput(
                name, null, List.of(), Map.of("area", List.of("华南")), null, null, external);
    }

    @Test
    void companyGroupsMakeMembersUntilTheNextSignInSaysOtherwise() {
        UserGroup g = fx.service.createGroup(ROOT, synced("华南区", List.of(" /销售/华南 ", "/销售/华南")));
        assertThat(g.externalGroups()).containsExactly("/销售/华南");
        String tenant = PermissionFixture.TENANT;
        long before = fx.directory.revision(tenant);
        // 没有对应关系的企业用户组不影响权限，也不推进版本
        fx.directory.record(tenant, "alice", List.of("/其他"));
        assertThat(fx.directory.resolve(ALICE).groups()).isEmpty();
        assertThat(fx.directory.revision(tenant)).isEqualTo(before);

        fx.directory.record(tenant, "alice", List.of("/其他", "/销售/华南"));
        assertThat(fx.directory.resolve(ALICE).groups()).containsExactly(g.id());
        assertThat(fx.directory.resolve(ALICE).attribute("area")).contains("华南");
        assertThat(fx.directory.revision(tenant)).isGreaterThan(before);
        assertThat(fx.service.user(ROOT, "alice").synced()).containsExactly(g.id());
        assertThat(fx.service.user(ROOT, "bob").synced()).isEmpty();

        // 未提交对应关系的修改保留原值，提交空列表才会清除
        UserGroup renamed =
                fx.service.updateGroup(
                        ROOT,
                        g.id(),
                        g.version(),
                        new GroupInput("华南", null, List.of(), g.attrs(), null));
        assertThat(renamed.externalGroups()).containsExactly("/销售/华南");

        fx.directory.record(tenant, "alice", List.of("/其他"));
        assertThat(fx.directory.resolve(ALICE).groups()).isEmpty();
        // 之后才建立的对应关系，按最近一次登录的记录立即生效
        UserGroup other = fx.service.createGroup(ROOT, synced("其他组", List.of("/其他")));
        assertThat(fx.directory.resolve(ALICE).groups()).containsExactly(other.id());
        fx.service.updateGroup(ROOT, other.id(), other.version(), synced("其他组", List.of()));
        assertThat(fx.directory.resolve(ALICE).groups()).isEmpty();
        assertThatThrownBy(
                        () -> fx.service.createGroup(ROOT, synced("长", List.of("x".repeat(257)))))
                .hasMessageContaining("企业用户组名称");
    }

    @Test
    void otherInstancesChangesShowAfterTheRecheckDelay() {
        assertThat(fx.directory.resolve(ALICE).groups()).isEmpty();
        fx.store.insertGroup(
                new UserGroup(
                        PermissionFixture.TENANT,
                        "g_remote",
                        "远程",
                        "",
                        List.of("alice"),
                        Map.of(),
                        null,
                        1,
                        "root",
                        fx.clock.instant(),
                        null,
                        List.of()));
        fx.store.bump(PermissionFixture.TENANT);
        assertThat(fx.directory.resolve(ALICE).groups()).isEmpty();
        int reads = fx.store.revisionReads;
        fx.clock.now = fx.clock.now.plus(Duration.ofSeconds(4));
        fx.directory.resolve(ALICE);
        assertThat(fx.store.revisionReads).isEqualTo(reads);
        fx.clock.now = fx.clock.now.plus(Duration.ofSeconds(2));
        assertThat(fx.directory.resolve(ALICE).groups()).containsExactly("g_remote");
        fx.clock.now = fx.clock.now.plus(Duration.ofSeconds(6));
        assertThat(fx.directory.resolve(ALICE).groups()).containsExactly("g_remote");
    }
}

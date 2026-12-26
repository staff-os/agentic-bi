package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.app.intelligence.GoalDirectory;
import io.staffos.app.intelligence.GoalPlans;
import io.staffos.app.intelligence.GoalPlans.Command;
import io.staffos.app.intelligence.GoalPlans.CopyRequest;
import io.staffos.app.intelligence.GoalPlans.Create;
import io.staffos.app.intelligence.GoalPlans.DraftRequest;
import io.staffos.app.intelligence.GoalPlans.Grant;
import io.staffos.app.intelligence.GoalPlans.GrantChange;
import io.staffos.app.intelligence.GoalPlans.Resolve;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:goals_workflow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class GoalPlansTest extends IsolatedApiTestSupport {
    private static final Scope ADMIN = DemoModel.admin("ada");
    private static final Scope EDITOR = DemoModel.steward("sam");
    private static final Scope EAST = DemoModel.analyst("east", "华东");
    private static final Grant OWNER = new Grant("USER", "ada", "*", "MANAGE", null);
    private static final String HEADER = "orgCode,parentCode,amount\n";
    private static final byte[] SAMPLE =
            (HEADER + "华东,,0\n华南,,120.39\n").getBytes(StandardCharsets.UTF_8);
    @Autowired GoalPlans plans;
    @Autowired GoalDirectory directory;

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private String prepare(String month) {
        var args = new Create(month, "gmv", "area");
        var request = key();
        var plan = plans.create(ADMIN, args, request);
        String id = plan.planId();
        assertThat(plans.create(ADMIN, args, request)).isEqualTo(plan);
        assertThatThrownBy(() -> plans.create(ADMIN, args, key())).isInstanceOf(BiException.class);
        var granted =
                plans.grant(
                        ADMIN,
                        id,
                        new GrantChange(
                                1,
                                List.of(
                                        OWNER,
                                        new Grant("USER", "sam", "*", "MANAGE", null),
                                        new Grant("USER", "east", "*", "READ", null))),
                        key());
        assertThat(granted.lockRev()).isEqualTo(2);
        return id;
    }

    private DraftRequest draft(String id) {
        var preview = plans.preview(EDITOR, id, SAMPLE, null);
        assertThat(preview.valid()).isTrue();
        return new DraftRequest(2, 0, preview.previewId(), "batch-1", "月度目标");
    }

    private void publish(String id, long rev, long head) {
        plans.command(EDITOR, id, rev, "submit", new Command(1, head), key());
        plans.command(ADMIN, id, rev, "approve", new Command(2, head), key());
        var pubKey = key();
        var first = plans.command(ADMIN, id, rev, "publish", new Command(3, head), pubKey);
        assertThat(first.state()).isEqualTo("PUBLISHED");
        assertThat(plans.command(ADMIN, id, rev, "publish", new Command(3, head), pubKey))
                .isEqualTo(first);
    }

    @Test
    void immutableHistoryWithdrawalAndAccessChanges() {
        String id = prepare("2026-08");
        var current = new Resolve(id, "华东", "CURRENT", null);
        plans.importDraft(EDITOR, id, draft(id), SAMPLE, null, key());
        assertThat(plans.resolve(EAST, current).target()).isNull();
        publish(id, 1, 0);
        assertThat(plans.resolve(EAST, current).target()).isZero();
        assertThatThrownBy(() -> plans.resolve(EAST, new Resolve(id, "华南", "CURRENT", null)))
                .isInstanceOf(BiException.class);
        plans.copy(EDITOR, id, new CopyRequest(4, 1, 1, "WITHDRAW", "撤销"), key());
        publish(id, 2, 1);
        assertThat(plans.resolve(EAST, current).target()).isNull();
        assertThat(plans.resolve(EAST, new Resolve(id, "华东", "ORIGINAL", null)).revision())
                .isEqualTo(1);
        plans.copy(EDITOR, id, new CopyRequest(6, 2, 1, "SET", "恢复"), key());
        publish(id, 3, 2);
        assertThat(plans.resolve(EAST, current).revision()).isEqualTo(3);
        plans.grant(ADMIN, id, new GrantChange(8, List.of(OWNER)), key());
        assertThatThrownBy(() -> plans.resolve(EAST, current)).isInstanceOf(BiException.class);
    }

    @Test
    void noPartialWritesOnInvalidCsvOrChangedPreview() {
        String id = prepare("2026-09");
        assertThat(plans.preview(EDITOR, id, new byte[] {(byte) 0xff}, null).valid()).isFalse();
        var bad = (HEADER + "华东,,5\n华北,,=5+9").getBytes(StandardCharsets.UTF_8);
        var request = draft(id);
        assertThat(plans.preview(EDITOR, id, bad, null).valid()).isFalse();
        assertThatThrownBy(() -> plans.importDraft(EDITOR, id, request, bad, null, key()))
                .isInstanceOf(BiException.class);
        var other = (HEADER + "华东,,5").getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> plans.importDraft(EDITOR, id, request, other, null, key()))
                .isInstanceOf(BiException.class);
        String original = key();
        var first = plans.importDraft(EDITOR, id, request, SAMPLE, null, original);
        assertThat(first.revision()).isEqualTo(1);
        assertThat(first.lines()).hasSize(2);
        plans.grant(ADMIN, id, new GrantChange(3, List.of(OWNER)), key());
        assertThatThrownBy(() -> plans.importDraft(EDITOR, id, request, SAMPLE, null, original))
                .isInstanceOf(BiException.class);
    }

    @Test
    void concurrentCandidatesAndIndependentReview() throws Exception {
        String id = prepare("2026-10");
        var first = draft(id);
        var second = draft(id);
        CountDownLatch ready = new CountDownLatch(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results =
                    List.of(first, second).stream()
                            .map(request ->
                                    executor.submit(() -> {
                                        ready.countDown();
                                        ready.await();
                                        try {
                                            plans.importDraft(
                                                    EDITOR, id, request, SAMPLE, null, key());
                                            return true;
                                        } catch (BiException e) {
                                            assertThat(e.code())
                                                    .isEqualTo(
                                                            io.staffos.common.ErrorCode.CONFLICT);
                                            return false;
                                        }
                                    }))
                            .toList();
            assertThat(List.of(results.getFirst().get(), results.getLast().get()))
                    .containsExactlyInAnyOrder(true, false);
        }
        plans.command(EDITOR, id, 1, "submit", new Command(1, 0), key());
        var samePerson = DemoModel.admin("sam");
        assertThatThrownBy(
                        () -> plans.command(samePerson, id, 1, "approve", new Command(2, 0), key()))
                .isInstanceOf(BiException.class);
        assertThat(plans.revision(ADMIN, id, 1).state()).isEqualTo("SUBMITTED");
    }

    @Test
    void concurrentPublishAndGroupReplayChecks() throws Exception {
        String id = prepare("2026-07");
        var lines =
                (HEADER + "合计,,150\n华东,合计,30\n华南,合计,40\n华北,合计,60").getBytes(StandardCharsets.UTF_8);
        StringBuilder days = new StringBuilder("orgCode,date,cumulative\n");
        for (int i = 1; i <= 31; i++) {
            days.append("华东,")
                    .append(java.time.LocalDate.of(2026, 7, i))
                    .append(",")
                    .append(i - 1)
                    .append("\n");
        }
        var curve = days.toString().getBytes(StandardCharsets.UTF_8);
        var result = plans.preview(EDITOR, id, lines, curve);
        assertThat(result.unallocated().get("合计")).isEqualByComparingTo("20");
        plans.importDraft(
                EDITOR,
                id,
                new DraftRequest(2, 0, result.previewId(), "quota", "确认未分配"),
                lines,
                curve,
                key());
        plans.command(EDITOR, id, 1, "submit", new Command(1, 0), key());
        plans.command(ADMIN, id, 1, "approve", new Command(2, 0), key());
        CountDownLatch ready = new CountDownLatch(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results =
                    List.of(key(), key()).stream()
                            .map(k ->
                                    executor.submit(() -> {
                                        ready.countDown();
                                        ready.await();
                                        try {
                                            plans.command(
                                                    ADMIN, id, 1, "publish", new Command(3, 0), k);
                                            return true;
                                        } catch (BiException e) {
                                            assertThat(e.code())
                                                    .isEqualTo(
                                                            io.staffos.common.ErrorCode.CONFLICT);
                                            return false;
                                        }
                                    }))
                            .toList();
            assertThat(List.of(results.getFirst().get(), results.getLast().get()))
                    .containsExactlyInAnyOrder(true, false);
        }
        var grant =
                plans.grant(
                        ADMIN,
                        id,
                        new GrantChange(
                                4, List.of(OWNER, new Grant("GROUP", "team", "华东", "READ", null))),
                        key());
        assertThat(grant.headEvent()).isEqualTo(1);
        var east =
                new Scope(
                        EAST.tenant(),
                        EAST.workspace(),
                        EAST.userId(),
                        EAST.roles(),
                        EAST.attributes(),
                        EAST.clearance(),
                        java.util.Set.of("team"));
        var current = new Resolve(id, "华东", "CURRENT", null);
        assertThat(plans.resolve(east, current).curve()).hasSize(31);
        assertThat(plans.binding(ADMIN, new Resolve(id, "合计", "CURRENT", null)).members())
                .containsExactlyInAnyOrder("华东", "华南", "华北");
        assertThatThrownBy(() -> plans.resolve(EAST, current)).isInstanceOf(BiException.class);
        assertThatThrownBy(() -> plans.resolve(east, new Resolve(id, "合计", "CURRENT", null)))
                .isInstanceOf(BiException.class);
        var outsider =
                new Scope(
                        "other",
                        east.workspace(),
                        east.userId(),
                        east.roles(),
                        east.attributes(),
                        east.clearance(),
                        east.groups());
        assertThatThrownBy(() -> plans.resolve(outsider, current)).isInstanceOf(BiException.class);
        assertThatThrownBy(() ->
                        plans.grant(
                                ADMIN,
                                id,
                                new GrantChange(
                                        5,
                                        List.of(
                                                OWNER,
                                                new Grant(
                                                        "GROUP",
                                                        "team",
                                                        "华东",
                                                        "READ",
                                                        java.time.Instant.EPOCH))),
                                key()))
                .isInstanceOf(BiException.class);
    }

    @Test
    void directorySeparatesManagementHistoryFromVisiblePublishedOrganizations() {
        String id = prepare("2026-05");
        assertThat(directory.candidates(ADMIN))
                .anyMatch(c -> c.metricKey().equals("gmv") && c.orgDimension().equals("area"));
        assertThat(directory.candidates(EDITOR)).isEmpty();
        var preview = plans.preview(EDITOR, id, SAMPLE, null);
        assertThat(preview.summary().count()).isEqualTo(2);
        assertThat(preview.summary().examples())
                .extracting(GoalDirectory.GoalAmount::amount)
                .containsExactlyInAnyOrder("0.00", "120.39");
        plans.importDraft(
                EDITOR,
                id,
                new DraftRequest(2, 0, preview.previewId(), "draft", "进入审核"),
                SAMPLE,
                null,
                key());
        assertThat(directory.visible(EAST)).noneMatch(v -> v.planId().equals(id));
        assertThat(directory.history(EDITOR, id).grants()).isEmpty();
        assertThat(directory.history(ADMIN, id).grants()).hasSize(3);
        assertThatThrownBy(() -> directory.history(EAST, id)).isInstanceOf(BiException.class);
        publish(id, 1, 0);
        var version = directory.history(ADMIN, id);
        assertThat(version.actions())
                .extracting(GoalDirectory.GoalAction::operation)
                .containsExactly("publish", "approve", "submit", "create");
        assertThat(directory.amounts(EDITOR, id, 1)).hasSize(2);
        assertThatThrownBy(() -> directory.amounts(EAST, id, 1)).isInstanceOf(BiException.class);
        assertThat(directory.visible(EAST))
                .filteredOn(v -> v.planId().equals(id))
                .singleElement()
                .satisfies(v -> assertThat(v.orgIds()).containsExactly("华东"));
        assertThat(directory.visible(DemoModel.analyst("unknown", "华东"))).isEmpty();
        plans.grant(ADMIN, id, new GrantChange(4, List.of(OWNER)), key());
        assertThat(directory.visible(EAST)).noneMatch(v -> v.planId().equals(id));
        assertThatThrownBy(() -> directory.history(EDITOR, id)).isInstanceOf(BiException.class);
    }
}

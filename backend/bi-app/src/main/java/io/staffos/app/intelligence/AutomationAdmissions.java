package io.staffos.app.intelligence;

import io.staffos.agent.DatasetChoices.Mode;
import io.staffos.app.store.AdmissionAlerts;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 自动化能力按租户启用。达标与否由使用记录和验证成绩决定，启用必须由管理员确认，越过警戒线时自动退回。
 *
 * <p>自动选数据集的实际模式只保存在 {@link DatasetChoiceRuntime}，这里记录每次变更时的依据。
 */
@Service
public class AutomationAdmissions {
    /** 自动退回时的操作人。 */
    static final String SYSTEM = "system";

    private final JdbcClient db;
    private final Clock clock;
    private final JsonMapper json;
    private final DatasetChoiceRuntime datasets;
    private final AutomationEvidence evidence;
    private final AdmissionAlerts alerts;

    public AutomationAdmissions(
            JdbcClient db,
            Clock clock,
            JsonMapper json,
            DatasetChoiceRuntime datasets,
            AutomationEvidence evidence,
            AdmissionAlerts alerts) {
        this.db = db;
        this.clock = clock;
        this.json = json;
        this.datasets = datasets;
        this.evidence = evidence;
        this.alerts = alerts;
    }

    /** 可以按租户启用的能力。 */
    public enum Capability {
        /** 没有指定数据集时直接选用。 */
        DATASET_CHOICE("自动选数据集"),
        /** 新建告警规则默认自动分析原因。 */
        ALERT_ANALYSIS("告警自动归因");

        private final String label;

        Capability(String label) {
            this.label = label;
        }
    }

    public enum State {
        /** 不判断也不统计。 */
        OFF,
        /** 只观察，不改变用户看到的内容。 */
        OBSERVING,
        ENABLED
    }

    /** 一次变更。前三项与状态同名。 */
    enum Action {
        OFF,
        OBSERVING,
        ENABLED,
        /** 系统自动退回，重新开始观察。 */
        RETURNED,
        /** 管理员标记需要重新验证，之前的成绩和观察都不再算数。 */
        RESET
    }

    /** 验证成绩的种类。 */
    public enum EvaluationKind {
        /** 真实盲测中系统自动选用数据集的题。 */
        DATASET_BLIND,
        /** 已知原因的归因样例。 */
        ATTRIBUTION_CASES,
        /** 用真实业务数据回放告警规则。 */
        ALERT_REPLAY
    }

    /**
     * 一项启用条件。
     *
     * @param required 要求
     * @param current 当前值
     * @param samples 样本数
     * @param missing 之后不再出错时还差多少次，不适用时为 0
     */
    public record Condition(
            String key,
            String name,
            String required,
            String current,
            int samples,
            int missing,
            boolean met) {}

    /**
     * 启用之后的最近一批使用。
     *
     * @param failed 被用户否定的次数，达到 {@code limit} 时自动退回
     */
    public record Recent(int checked, int failed, int window, int limit) {}

    /**
     * 一项能力。
     *
     * @param returned 当前状态是系统自动退回的
     * @param recent 仅在已启用时提供
     */
    public record CapabilityView(
            Capability capability,
            State state,
            long revision,
            boolean returned,
            @Nullable String actor,
            @Nullable Instant changedAt,
            boolean ready,
            List<Condition> conditions,
            @Nullable Recent recent) {}

    public record AdmissionView(boolean canManage, List<CapabilityView> capabilities) {}

    /**
     * 一次变更请求。
     *
     * @param state 目标状态
     * @param revalidate 标记需要重新验证，此时不填目标状态
     * @param acknowledged 条件未满足时仍要启用
     */
    public record AdmissionChange(
            @Nullable Long revision,
            @Nullable State state,
            boolean revalidate,
            boolean acknowledged) {}

    /**
     * 验证成绩的汇总数字，不含题目。
     *
     * @param reference 材料的摘要或编号，同一套材料只接受首次成绩
     * @param failed 不正确的数量，待复核的也算
     * @param wrong 其中错误执行的数量，仅用于盲测
     */
    public record EvaluationDraft(
            @Nullable EvaluationKind kind,
            @Nullable String reference,
            int total,
            int failed,
            int wrong) {}

    private record Entry(long revision, Action action, String actor, Instant changedAt) {}

    public AdmissionView view(Scope scope) {
        String tenant = scope.tenant();
        return new AdmissionView(
                scope.isAdmin(),
                Arrays.stream(Capability.values()).map(c -> capability(tenant, c)).toList());
    }

    /** 这个租户是否已经启用。 */
    public boolean enabled(String tenant, Capability capability) {
        return state(tenant, capability, latest(tenant, capability).orElse(null)) == State.ENABLED;
    }

    private CapabilityView capability(String tenant, Capability c) {
        Entry last = latest(tenant, c).orElse(null);
        State state = state(tenant, c, last);
        var conditions = conditions(tenant, c);
        String actor = last == null ? null : last.actor();
        Instant at = last == null ? null : last.changedAt();
        boolean returned = last != null && last.action() == Action.RETURNED;
        if (c == Capability.DATASET_CHOICE) {
            // 模式也可以从原来的接口切换，以实际生效的为准。
            var now = datasets.current(tenant);
            returned &= SYSTEM.equals(now.actor());
            actor = now.actor();
            at = now.changedAt();
        }
        return new CapabilityView(
                c,
                state,
                last == null ? 0 : last.revision(),
                returned,
                actor,
                at,
                conditions.stream().allMatch(Condition::met),
                conditions,
                state == State.ENABLED
                        ? evidence.recent(tenant, c, at == null ? Instant.EPOCH : at)
                        : null);
    }

    private State state(String tenant, Capability c, @Nullable Entry last) {
        if (c == Capability.DATASET_CHOICE) {
            return switch (datasets.mode(tenant)) {
                case OFF -> State.OFF;
                case SHADOW -> State.OBSERVING;
                case ACTIVE -> State.ENABLED;
            };
        }
        return last != null && last.action() == Action.ENABLED ? State.ENABLED : State.OBSERVING;
    }

    private List<Condition> conditions(String tenant, Capability c) {
        Instant reset = since(tenant, c, List.of(Action.RESET));
        Instant observed = since(tenant, c, List.of(Action.RESET, Action.RETURNED));
        return evidence.conditions(tenant, c, reset, observed);
    }

    private Instant since(String tenant, Capability c, List<Action> actions) {
        return db.sql(
                        """
                        SELECT MAX(changed_at) FROM automation_admission
                        WHERE tenant=:tenant AND capability=:capability AND action IN (:actions)
                        """)
                .param("tenant", tenant)
                .param("capability", c.name())
                .param("actions", actions.stream().map(Action::name).toList())
                .query((rs, n) -> Optional.ofNullable(rs.getTimestamp(1)))
                .single()
                .map(Timestamp::toInstant)
                .orElse(Instant.EPOCH);
    }

    private Optional<Entry> latest(String tenant, Capability c) {
        return db.sql(
                        """
                        SELECT revision, action, actor, changed_at FROM automation_admission
                        WHERE tenant=? AND capability=? ORDER BY revision DESC LIMIT 1
                        """)
                .params(tenant, c.name())
                .query((rs, n) ->
                        new Entry(
                                rs.getLong(1),
                                Action.valueOf(rs.getString(2)),
                                rs.getString(3),
                                rs.getTimestamp(4).toInstant()))
                .optional();
    }

    @Transactional
    public AdmissionView change(Scope scope, Capability c, AdmissionChange change) {
        requireAdmin(scope);
        String tenant = scope.tenant();
        Long revision = change.revision();
        State target = change.state();
        if (revision == null || (target == null) != change.revalidate()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择要切换的状态并提供当前版本");
        }
        if (target == State.OFF && c != Capability.DATASET_CHOICE) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "这项能力不能关闭统计，请在告警规则中取消自动分析");
        }
        Entry last = latest(tenant, c).orElse(null);
        if (revision != (last == null ? 0 : last.revision())) {
            throw conflict();
        }
        State now = state(tenant, c, last);
        if (target == now) {
            // 选表模式与修订分两次读取，若中间已有别人提交，应提示版本冲突。
            if (c == Capability.DATASET_CHOICE
                    && !revision.equals(latest(tenant, c).map(Entry::revision).orElse(0L))) {
                throw conflict();
            }
            throw new BiException(ErrorCode.INVALID_REQUEST, "已经是这个状态");
        }
        var conditions = conditions(tenant, c);
        if (target == State.ENABLED
                && !change.acknowledged()
                && !conditions.stream().allMatch(Condition::met)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "还有条件未满足，确认了解后才能启用");
        }
        Action action = target == null ? Action.RESET : Action.valueOf(target.name());
        write(tenant, c, revision, action, conditions, scope.userId());
        if (c == Capability.DATASET_CHOICE) {
            // 标记重新验证时，正在使用的先回到观察，已关闭的保持关闭。
            State next = target != null ? target : now == State.ENABLED ? State.OBSERVING : now;
            if (next != now) {
                datasets.write(
                        tenant, datasets.current(tenant).revision(), mode(next), scope.userId());
            }
        }
        return view(scope);
    }

    private static Mode mode(State state) {
        return switch (state) {
            case OFF -> Mode.OFF;
            case OBSERVING -> Mode.SHADOW;
            case ENABLED -> Mode.ACTIVE;
        };
    }

    private void write(
            String tenant,
            Capability c,
            long revision,
            Action action,
            List<Condition> conditions,
            String actor) {
        Map<String, Object> basis = new LinkedHashMap<>();
        for (Condition k : conditions) {
            basis.put(
                    k.key(),
                    Map.of("met", k.met(), "samples", k.samples(), "current", k.current()));
        }
        try {
            db.sql(
                            """
                            INSERT INTO automation_admission
                            (tenant,capability,revision,action,evidence,actor,changed_at)
                            VALUES(?,?,?,?,?,?,?)
                            """)
                    .params(
                            tenant,
                            c.name(),
                            revision + 1,
                            action.name(),
                            json.writeValueAsString(basis),
                            actor,
                            Timestamp.from(clock.instant()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw conflict();
        }
    }

    /** 登记一次验证成绩。同一套材料反复运行会越来越好看，所以只接受首次。 */
    @Transactional
    public AdmissionView record(Scope scope, EvaluationDraft draft) {
        requireAdmin(scope);
        EvaluationKind kind = draft.kind();
        String reference = draft.reference();
        if (kind == null
                || reference == null
                || !reference.matches("[\\w.:/\\-\\p{IsHan}]{4,80}")) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请填写成绩种类和材料编号（4 到 80 个字，不含空格）");
        }
        if (draft.total() < 1
                || draft.failed() < 0
                || draft.failed() > draft.total()
                || draft.wrong() < 0
                || draft.wrong() > draft.failed()
                || kind != EvaluationKind.DATASET_BLIND && draft.wrong() != 0) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "数量不合理：总数至少为 1，不正确的数量不能超过总数");
        }
        try {
            db.sql(
                            """
                            INSERT INTO automation_evaluation
                            (tenant,kind,reference,total,failed,wrong,actor,created_at)
                            VALUES(?,?,?,?,?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            kind.name(),
                            reference,
                            draft.total(),
                            draft.failed(),
                            draft.wrong(),
                            scope.userId(),
                            Timestamp.from(clock.instant()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new BiException(ErrorCode.CONFLICT, "这套材料已经登记过首次成绩，不能重复登记");
        }
        return view(scope);
    }

    /** 刚收到一次否定，最近一批里否定过多时退回观察并通知管理员。 */
    @EventListener
    @Transactional
    public void guard(AutomationDisputed event) {
        String tenant = event.tenant();
        Capability c = event.capability();
        CapabilityView now = capability(tenant, c);
        Recent recent = now.recent();
        if (recent == null || recent.failed() < recent.limit()) {
            return;
        }
        write(tenant, c, now.revision(), Action.RETURNED, now.conditions(), SYSTEM);
        if (c == Capability.DATASET_CHOICE) {
            datasets.write(tenant, datasets.current(tenant).revision(), Mode.SHADOW, SYSTEM);
        }
        alerts.returned(
                tenant,
                c.name() + ":" + (now.revision() + 1),
                c.label,
                "最近 " + recent.checked() + " 次中有 " + recent.failed() + " 次被用户否定。",
                c == Capability.DATASET_CHOICE
                        ? "没有指定数据集的问题恢复为原来的反问方式，系统只在后台统计。"
                        : "新建告警规则不再默认勾选自动分析。已有规则不变，告警照常发送。");
    }

    private static void requireAdmin(Scope scope) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅租户管理员可以调整自动化能力");
        }
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "状态已被其他人修改，请刷新后重试");
    }
}

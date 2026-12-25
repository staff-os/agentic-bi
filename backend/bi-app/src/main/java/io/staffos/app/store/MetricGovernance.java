package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.metrics.MetricService;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.service.SemanticRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 口径评审按版本串行处理。每一层内全员会签，全部批准后才可发布。 */
@Service
public class MetricGovernance {
    private final JdbcClient db;
    private final JsonMapper json;
    private final MetricService metrics;
    private final MetricChangeStore changes;
    private final SemanticRepository semantics;
    private final UserDirectory users;
    private final Clock clock;

    public MetricGovernance(
            JdbcClient db,
            JsonMapper json,
            MetricService metrics,
            MetricChangeStore changes,
            SemanticRepository semantics,
            UserDirectory users,
            Clock clock) {
        this.db = db;
        this.json = json;
        this.metrics = metrics;
        this.changes = changes;
        this.semantics = semantics;
        this.users = users;
        this.clock = clock;
    }

    public record MetricPolicy(List<List<String>> stages, @Nullable Instant effectiveAt) {
        public MetricPolicy {
            stages = stages == null ? List.of() : List.copyOf(stages);
        }
    }

    public record Vote(String reviewer, Instant at, @Nullable String comment) {}

    public record Approval(String tenant, MetricPolicy policy, List<Vote> votes, boolean ready) {
        public List<String> waiting() {
            var done = votes.stream().map(Vote::reviewer).toList();
            for (var group : policy.stages()) {
                var remaining = group.stream().filter(x -> !done.contains(x)).toList();
                if (!remaining.isEmpty()) {
                    return remaining;
                }
            }
            return List.of();
        }
    }

    public record Progress(
            MetricPolicy policy,
            List<Vote> votes,
            List<String> waiting,
            boolean ready,
            boolean canVote) {}

    public record Steward(String id, String name) {}

    public record Management(
            String owner,
            boolean offline,
            String expectedOwner,
            boolean expectedOffline,
            String reason) {}

    private static boolean steward(Scope s) {
        return s.isAdmin() || s.hasRole(Scope.DATA_STEWARD);
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    private static BiException denied() {
        return new BiException(ErrorCode.PERMISSION_DENIED, "当前用户不能处理此评审或指标");
    }

    public List<Steward> candidates(Scope s) {
        if (!steward(s)) {
            throw denied();
        }
        return users.list(s.tenant()).stream()
                .filter(u -> steward(u.scope()) && !u.stale(clock.instant()))
                .map(u -> new Steward(u.userId(), u.name()))
                .toList();
    }

    private Scope reviewer(String tenant, String user) {
        return users.find(tenant, user)
                .filter(p -> !p.stale(clock.instant()))
                .map(UserProfile::scope)
                .filter(MetricGovernance::steward)
                .orElseThrow(() -> invalid("请选择本租户近期登录的数据管理员或平台管理员"));
    }

    public void manage(Scope scope, String key, Management op) {
        if (!steward(scope)) {
            throw denied();
        }
        metrics.read().detail(scope, key);
        semantics.requireEditable(Owned.METRIC, key, scope);
        if (op.reason() == null || op.reason().isBlank() || op.reason().length() > 500) {
            throw invalid("请填写 1–500 字的变更原因");
        }
        if (op.owner() == null || op.owner().isBlank()) {
            throw invalid("请选择负责人");
        }
        if (!op.owner().equals(op.expectedOwner())) {
            reviewer(scope.tenant(), op.owner());
        }
        if (changes.changes(key).stream().anyMatch(CaliberChange::open)) {
            throw invalid("请先完成或撤回当前口径变更");
        }
        semantics.update(builder -> {
            var model = semantics.current();
            var x = model.metric(key).orElseThrow(() -> invalid("指标尚未发布"));
            if (!x.owner().equals(op.expectedOwner())
                    || Boolean.TRUE.equals(x.offline()) != op.expectedOffline()) {
                throw new BiException(ErrorCode.CONFLICT, "指标已变更，请刷新后再试");
            }
            if (op.offline()
                    && model.metrics().stream()
                            .anyMatch(m ->
                                    !Boolean.TRUE.equals(m.offline())
                                            && m.dependsOn().contains(key))) {
                throw invalid("存在使用此指标的在线复合指标，请先处理依赖");
            }
            if (!op.offline()
                    && x.dependsOn().stream()
                            .anyMatch(k ->
                                    model.metric(k)
                                            .map(m -> Boolean.TRUE.equals(m.offline()))
                                            .orElse(true))) {
                throw invalid("请先恢复依赖指标");
            }
            return builder.putMetric(x.governed(op.owner(), op.offline()));
        });
        db.sql("INSERT INTO metric_lifecycle(metric_key,actor,changed_at,payload) VALUES(?,?,?,?)")
                .params(
                        key,
                        scope.userId(),
                        Timestamp.from(clock.instant()),
                        json.writeValueAsString(op))
                .update();
    }

    public void register(Scope scope, CaliberChange c, @Nullable MetricPolicy plan) {
        requireStarted(c, plan == null ? null : plan.effectiveAt());
        if (plan == null) {
            return;
        }
        var seen = new HashSet<String>();
        if (plan.stages().size() > 5) {
            throw invalid("最多五级审批");
        }
        for (var group : plan.stages()) {
            if (group.isEmpty() || group.size() > 10) {
                throw invalid("每级需要 1 至 10 名评审人");
            }
            for (var id : group) {
                if (id == null || id.equals(scope.userId()) || !seen.add(id)) {
                    throw invalid("不能选择自己或重复的评审人");
                }
                reviewer(scope.tenant(), id);
            }
        }
        Instant at = plan.effectiveAt();
        if (at != null && !at.isAfter(clock.instant())) {
            throw invalid("生效时间必须晚于当前时间");
        }
        db.sql("INSERT INTO metric_approval(caliber_id,tenant,payload) VALUES(?,?,?)")
                .params(
                        c.caliberId(),
                        scope.tenant(),
                        json.writeValueAsString(
                                new Approval(scope.tenant(), plan, List.of(), false)))
                .update();
    }

    /** 计划生效时间决定何时切换当前口径，不能早于口径生效日期，否则切换后的结果与标注的日期不符。 */
    private void requireStarted(CaliberChange c, @Nullable Instant plannedAt) {
        LocalDate from = c.definition().effectiveFrom();
        Instant at = plannedAt == null ? clock.instant() : plannedAt;
        if (from != null && from.isAfter(LocalDate.ofInstant(at, clock.getZone()))) {
            throw invalid(
                    plannedAt == null
                            ? "口径生效日期 " + from + " 还没有到，请在「审批与生效时间」中设置不早于这一天的计划生效时间"
                            : "计划生效时间不能早于口径生效日期 " + from);
        }
    }

    private Optional<Approval> load(String id) {
        return db.sql("SELECT payload FROM metric_approval WHERE caliber_id=?")
                .param(id)
                .query((rs, i) -> json.readValue(rs.getString(1), Approval.class))
                .optional();
    }

    public Optional<Progress> progress(Scope scope, String key, int v) {
        if (!steward(scope)) {
            throw denied();
        }
        metrics.read().detail(scope, key);
        return load(key + "@v" + v)
                .filter(p -> p.tenant().equals(scope.tenant()))
                .map(p ->
                        new Progress(
                                p.policy(),
                                p.votes(),
                                p.waiting(),
                                p.ready(),
                                !p.ready()
                                        && (p.policy().stages().isEmpty()
                                                || p.waiting().contains(scope.userId()))));
    }

    private void lock(String id) {
        db.sql("SELECT caliber_id FROM metric_caliber_change WHERE caliber_id=? FOR UPDATE")
                .param(id)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "评审版本不存在"));
    }

    @Transactional
    public CaliberChange withdraw(Scope s, String key, int version) {
        String id = key + "@v" + version;
        lock(id);
        var p = load(id);
        if (p.isPresent() && !p.get().tenant().equals(s.tenant())) {
            throw denied();
        }
        var c = metrics.withdraw(s, key, version);
        db.sql("DELETE FROM metric_approval WHERE caliber_id=?").param(id).update();
        return c;
    }

    @Transactional
    public CaliberChange decide(
            Scope s, String key, int version, boolean approve, @Nullable String comment) {
        if (!steward(s)) {
            throw denied();
        }
        String id = key + "@v" + version;
        lock(id);
        var flow = load(id).orElse(null);
        if (flow == null) {
            return approve
                    ? metrics.approve(s, key, version, comment)
                    : metrics.reject(s, key, version, comment);
        }
        var c = changes.change(id).orElseThrow();
        if (c.status() != CaliberChange.Status.REVIEW || flow.ready()) {
            throw new BiException(ErrorCode.CONFLICT, "该评审已经处理完成");
        }
        if (!s.tenant().equals(flow.tenant())
                || s.userId().equals(c.proposedBy())
                || !flow.policy().stages().isEmpty() && !flow.waiting().contains(s.userId())) {
            throw denied();
        }
        metrics.read().detail(s, key);
        if (!approve) {
            var rejected = metrics.reject(s, key, version, comment);
            db.sql("DELETE FROM metric_approval WHERE caliber_id=?").param(id).update();
            return rejected;
        }
        if (comment != null && comment.length() > 500) {
            throw invalid("评审意见最多 500 字");
        }
        var votes = new ArrayList<>(flow.votes());
        votes.add(new Vote(s.userId(), clock.instant(), comment));
        var next = new Approval(flow.tenant(), flow.policy(), votes, false);
        boolean complete = next.waiting().isEmpty();
        Instant at = flow.policy().effectiveAt();
        Timestamp due =
                complete && at != null && at.isAfter(clock.instant()) ? Timestamp.from(at) : null;
        db.sql("UPDATE metric_approval SET payload=?,due_at=? WHERE caliber_id=?")
                .params(
                        json.writeValueAsString(
                                new Approval(flow.tenant(), flow.policy(), votes, complete)),
                        due,
                        id)
                .update();
        return complete && due == null ? metrics.approve(s, key, version, comment) : c;
    }

    public List<String> due() {
        return db.sql("SELECT caliber_id FROM metric_approval WHERE due_at<=? ORDER BY due_at")
                .param(Timestamp.from(clock.instant()))
                .query(String.class)
                .list();
    }

    @Transactional
    public void activate(String id) {
        lock(id);
        var flow = load(id).orElse(null);
        if (flow == null || !flow.ready()) {
            return;
        }
        int n =
                db.sql("UPDATE metric_approval SET due_at=NULL WHERE caliber_id=? AND due_at<=?")
                        .params(id, Timestamp.from(clock.instant()))
                        .update();
        if (n == 0) {
            return;
        }
        var c = changes.change(id).orElseThrow();
        for (var vote : flow.votes()) {
            reviewer(flow.tenant(), vote.reviewer());
        }
        var last = flow.votes().getLast();
        metrics.approve(
                reviewer(flow.tenant(), last.reviewer()), c.metric(), c.version(), last.comment());
    }
}

package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.goal.GoalImport;
import io.staffos.semantic.service.SemanticRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** 菜单、组织授权和管理流程的只读视图。普通读者只能看到当前已发布的授权组织。 */
@Service
public class GoalDirectory {
    public record VisibleGoal(
            String planId,
            String month,
            String metricKey,
            String metricName,
            List<String> metricSynonyms,
            String orgDimension,
            String orgName,
            List<String> orgIds) {}

    public record GoalCandidate(
            String metricKey,
            String metricName,
            String orgDimension,
            String orgName,
            List<String> orgIds) {}

    public record GoalVersion(
            long revision,
            long workflowRev,
            String kind,
            String state,
            String creator,
            @Nullable String submittedBy,
            @Nullable String approvedBy,
            @Nullable Long eventNo,
            @Nullable Instant effectiveAt,
            String reason,
            String sourceBatch) {}

    public record GoalAction(long revision, long seq, String operation, String actor, Instant at) {}

    public record GoalHistory(
            GoalPlans.Plan plan,
            String metricName,
            String orgName,
            List<String> orgIds,
            boolean manage,
            boolean review,
            boolean administer,
            List<GoalPlans.Grant> grants,
            List<GoalVersion> versions,
            List<GoalAction> actions) {}

    public record GoalAmount(String orgCode, String parentCode, String amount) {
        static GoalAmount of(GoalImport.GoalLine line) {
            return new GoalAmount(line.orgCode(), line.parentCode(), line.amount().toPlainString());
        }
    }

    public record GoalPreviewSummary(
            int count, List<GoalAmount> examples, Map<String, String> unallocated) {}

    private final GoalPlans plans;
    private final GoalCatalog catalog;
    private final SemanticRepository semantics;
    private final JdbcClient db;
    private final Clock clock;

    public GoalDirectory(
            GoalPlans plans,
            GoalCatalog catalog,
            SemanticRepository semantics,
            JdbcClient db,
            Clock clock) {
        this.plans = plans;
        this.catalog = catalog;
        this.semantics = semantics;
        this.db = db;
        this.clock = clock;
    }

    static GoalPreviewSummary summary(GoalImport.Batch batch) {
        return new GoalPreviewSummary(
                batch.lines().size(),
                batch.lines().stream().limit(20).map(GoalAmount::of).toList(),
                strings(batch.unallocated()));
    }

    private static Map<String, String> strings(Map<String, BigDecimal> input) {
        return input.entrySet().stream()
                .collect(
                        java.util.stream.Collectors.toMap(
                                Map.Entry::getKey, e -> e.getValue().toPlainString()));
    }

    public List<GoalCandidate> candidates(Scope who) {
        if (!who.isAdmin()) {
            return List.of();
        }
        var model = semantics.current(who);
        var found = new ArrayList<GoalCandidate>();
        for (var metric : model.metrics()) {
            for (String source : model.datasetsOf(metric.key())) {
                var dataset = model.dataset(source).orElse(null);
                if (dataset == null) {
                    continue;
                }
                for (var field : dataset.fields()) {
                    var key = field.dimension();
                    if (key == null) {
                        continue;
                    }
                    try {
                        var b = catalog.require(who, metric.key(), key);
                        b.requireFull();
                        found.add(
                                new GoalCandidate(
                                        metric.key(),
                                        metric.name(),
                                        key,
                                        model.dimension(key).orElseThrow().name(),
                                        b.members().stream().sorted().toList()));
                    } catch (BiException ignored) {
                        // 不符合正向人民币或组织范围要求的业务定义不作为候选。
                    }
                }
            }
        }
        return found.stream().distinct().toList();
    }

    private record Head(
            String id,
            String month,
            String metric,
            String dimension,
            long revision,
            String binding) {}

    private Set<String> readable(Scope who, String id) {
        var allowed = new HashSet<String>();
        db
                .sql(
                        "SELECT principal_type,principal_id,org_id FROM goal_grant WHERE tenant=?"
                                + " AND plan_id=? AND (expires_at IS NULL OR expires_at>?)")
                .params(who.tenant(), id, Timestamp.from(clock.instant()))
                .query((rs, n) -> {
                    String key = rs.getString(2);
                    return ("USER".equals(rs.getString(1))
                                    ? who.userId().equals(key)
                                    : who.groups().contains(key))
                            ? rs.getString(3)
                            : "";
                })
                .list()
                .stream()
                .filter(s -> !s.isEmpty())
                .forEach(allowed::add);
        return allowed;
    }

    public List<VisibleGoal> visible(Scope who) {
        var list = new ArrayList<VisibleGoal>();
        var model = semantics.current(who);
        var heads =
                db.sql(
                                """
                                SELECT p.plan_id,p.month_start,p.metric_key,p.org_system,r.rev,r.binding_digest
                                FROM goal_plan p INNER JOIN goal_event e ON p.tenant=e.tenant AND p.plan_id=e.plan_id AND p.head_event=e.event_no
                                INNER JOIN goal_revision r ON r.tenant=p.tenant AND r.plan_id=p.plan_id AND r.rev=e.rev
                                WHERE p.tenant=? AND p.business_zone=? AND e.kind='SET' AND r.state='PUBLISHED' AND e.effective_at<=?
                                ORDER BY p.month_start DESC,p.plan_id
                                """)
                        .params(
                                who.tenant(),
                                clock.getZone().getId(),
                                Timestamp.from(clock.instant()))
                        .query((rs, n) ->
                                new Head(
                                        rs.getString(1),
                                        java.time.YearMonth.from(
                                                        rs.getObject(2, java.time.LocalDate.class))
                                                .toString(),
                                        rs.getString(3),
                                        rs.getString(4),
                                        rs.getLong(5),
                                        rs.getString(6)))
                        .list();
        for (var head : heads) {
            var grant = readable(who, head.id());
            if (grant.isEmpty()) {
                continue;
            }
            try {
                var b = catalog.require(who, head.metric(), head.dimension());
                if (!b.digest().equals(head.binding())) {
                    continue;
                }
                var groups = new java.util.TreeMap<String, List<String>>();
                db.sql(
                                "SELECT org_id,dimension_value_ref FROM goal_org_member WHERE"
                                        + " tenant=? AND plan_id=? AND rev=?")
                        .params(who.tenant(), head.id(), head.revision())
                        .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2)))
                        .list()
                        .forEach(e ->
                                groups.computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                                        .add(e.getValue()));
                var authorized =
                        groups.entrySet().stream()
                                .filter(e -> grant.contains("*") || grant.contains(e.getKey()))
                                .filter(e -> b.allowed().containsAll(e.getValue()))
                                .map(Map.Entry::getKey)
                                .toList();
                if (!authorized.isEmpty()) {
                    var metric = model.metric(head.metric()).orElseThrow(GoalCatalog::hidden);
                    list.add(
                            new VisibleGoal(
                                    head.id(),
                                    head.month(),
                                    head.metric(),
                                    metric.name(),
                                    metric.synonyms(),
                                    head.dimension(),
                                    model.dimension(head.dimension())
                                            .orElseThrow(GoalCatalog::hidden)
                                            .name(),
                                    authorized));
                }
            } catch (BiException ignored) {
                // 撤权或绑定变化的计划不暴露名称、成员和数量。
            }
        }
        return List.copyOf(list);
    }

    private List<GoalPlans.Grant> grants(Scope who, String id) {
        return db.sql(
                        "SELECT * FROM goal_grant WHERE tenant=? AND plan_id=? ORDER BY"
                                + " principal_type,principal_id,org_id,permission")
                .params(who.tenant(), id)
                .query((rs, n) -> {
                    var expiry = rs.getTimestamp("expires_at");
                    return new GoalPlans.Grant(
                            rs.getString("principal_type"),
                            rs.getString("principal_id"),
                            rs.getString("org_id"),
                            rs.getString("permission"),
                            expiry == null ? null : expiry.toInstant());
                })
                .list();
    }

    public GoalHistory history(Scope who, String id) {
        var plan = plans.head(who, id, false);
        boolean manage =
                (who.isAdmin() || who.hasRole(Scope.DATA_STEWARD))
                        && plans.has(who, id, "*", "MANAGE");
        boolean review =
                (who.isAdmin() || who.hasRole("finance_reviewer"))
                        && plans.has(who, id, "*", "REVIEW");
        var b = plans.full(who, plan, !manage);
        var versions =
                db.sql(
                                """
                                SELECT r.*,e.event_no,e.effective_at FROM goal_revision r LEFT JOIN goal_event e
                                ON e.tenant=r.tenant AND e.plan_id=r.plan_id AND e.rev=r.rev
                                WHERE r.tenant=? AND r.plan_id=? AND r.binding_digest=? ORDER BY r.rev DESC
                                """)
                        .params(who.tenant(), id, b.digest())
                        .query((rs, n) -> {
                            var at = rs.getTimestamp("effective_at");
                            return new GoalVersion(
                                    rs.getLong("rev"),
                                    rs.getLong("workflow_rev"),
                                    rs.getString("kind"),
                                    rs.getString("state"),
                                    rs.getString("creator"),
                                    rs.getString("submitted_by"),
                                    rs.getString("approved_by"),
                                    rs.getObject("event_no", Long.class),
                                    at == null ? null : at.toInstant(),
                                    rs.getString("reason"),
                                    rs.getString("source_batch"));
                        })
                        .list();
        var actions =
                db.sql(
                                """
                                SELECT a.* FROM goal_review a INNER JOIN goal_revision r ON r.tenant=a.tenant AND r.plan_id=a.plan_id AND a.rev=r.rev
                                WHERE a.tenant=? AND a.plan_id=? AND r.binding_digest=? ORDER BY a.rev DESC,a.seq DESC
                                """)
                        .params(who.tenant(), id, b.digest())
                        .query((rs, n) ->
                                new GoalAction(
                                        rs.getLong("rev"),
                                        rs.getLong("seq"),
                                        rs.getString("operation"),
                                        rs.getString("actor"),
                                        rs.getTimestamp("reviewed_at").toInstant()))
                        .list();
        var model = semantics.current(who);
        boolean admin = manage && who.isAdmin();
        return new GoalHistory(
                plan,
                model.metric(plan.metricKey()).orElseThrow(GoalCatalog::hidden).name(),
                model.dimension(plan.orgDimension()).orElseThrow(GoalCatalog::hidden).name(),
                b.members().stream().sorted().toList(),
                manage,
                review,
                admin,
                admin ? grants(who, id) : List.of(),
                versions,
                actions);
    }

    public List<GoalAmount> amounts(Scope who, String id, long rev) {
        return plans.revision(who, id, rev).lines().stream().map(GoalAmount::of).toList();
    }
}

package io.staffos.app.intelligence;

import io.staffos.app.intelligence.GoalPlans.BoundGoal;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.goal.GoalProgress.Control;
import io.staffos.reconcile.Reconciliation;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 水位是复核人对冻结来源和具体组织的确认。最大记录日期本身不能证明没有漏数。 */
@Service
public class GoalAssurance {
    public record Attestation(
            String planId,
            String orgId,
            long revision,
            LocalDate throughDate,
            LocalDate dataThrough,
            String attestation,
            @Nullable String runId) {}

    public record Proof(@Nullable LocalDate dataThrough, Control control) {}

    private record Saved(LocalDate day, @Nullable String run) {}

    private final JdbcClient db;
    private final Clock clock;
    private final GoalPlans plans;
    private final FrozenSources frozen;
    private final SemanticRepository semantics;
    private final ReconciliationBook book;
    private final ReconciliationTasks tasks;
    private final boolean mandatory;

    public GoalAssurance(
            JdbcClient db,
            Clock clock,
            GoalPlans plans,
            FrozenSources frozen,
            SemanticRepository semantics,
            ReconciliationBook book,
            ReconciliationTasks tasks,
            @Value("${bi.goals.reconciliation-required:false}") boolean mandatory) {
        this.db = db;
        this.clock = clock;
        this.plans = plans;
        this.frozen = frozen;
        this.semantics = semantics;
        this.book = book;
        this.tasks = tasks;
        this.mandatory = mandatory;
    }

    private @Nullable String batch(Scope scope, BoundGoal goal) {
        var model = semantics.current(scope);
        var c = model.caliber(goal.value().caliberId()).orElseThrow(GoalCatalog::hidden);
        var ds = model.dataset(c.dataset()).orElseThrow(GoalCatalog::hidden);
        return frozen.find(scope, ds)
                .map(b ->
                        Hashing.sha256(
                                b.reference() + "|" + goal.bindingDigest() + "|" + b.revision()))
                .orElse(null);
    }

    @Transactional
    public Proof attest(Scope scope, Attestation a) {
        if (!ReconciliationBook.reviewer(scope)) {
            throw GoalCatalog.hidden();
        }
        if (a.throughDate() == null
                || a.dataThrough() == null
                || a.attestation() == null
                || !a.attestation().matches("[a-zA-Z0-9_.-]{3,80}")
                || a.dataThrough().isAfter(LocalDate.now(clock))) {
            throw invalid();
        }
        var goal =
                plans.binding(scope, new GoalPlans.Resolve(a.planId(), a.orgId(), "CURRENT", null));
        if (!Objects.equals(goal.value().revision(), a.revision())
                || goal.value().target() == null
                || !YearMonth.from(a.throughDate()).toString().equals(goal.value().month())
                || a.throughDate().isAfter(LocalDate.now(clock))) {
            throw invalid();
        }
        var key = batch(scope, goal);
        if (key == null) {
            throw invalid();
        }
        String editor =
                db.sql(
                                "SELECT submitted_by FROM goal_revision WHERE tenant=? AND"
                                        + " plan_id=? AND rev=?")
                        .params(scope.tenant(), a.planId(), a.revision())
                        .query(String.class)
                        .single();
        if (scope.userId().equals(editor)) {
            throw GoalCatalog.hidden();
        }
        String run = a.runId();
        if (mandatory && run == null) {
            throw invalid();
        }
        if (run != null) {
            validateRun(scope, goal, a.throughDate(), run);
        }
        try {
            db.sql(
                            """
                            INSERT INTO goal_assurance(tenant,plan_id,rev,org_id,through_date,data_through,batch_ref,attestation,run_id,actor)
                            VALUES(?,?,?,?,?,?,?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            a.planId(),
                            a.revision(),
                            a.orgId(),
                            a.throughDate(),
                            a.dataThrough(),
                            key,
                            a.attestation())
                    .param(run)
                    .param(scope.userId())
                    .update();
        } catch (DuplicateKeyException conflict) {
            throw GoalActuals.changed();
        }
        if (!key.equals(batch(scope, goal))) {
            throw GoalActuals.changed();
        }
        return inspect(scope, goal, a.throughDate());
    }

    private void validateRun(Scope scope, BoundGoal goal, LocalDate day, String run) {
        var v = tasks.view(scope, run);
        var saved = book.get(scope, v.specId(), v.rev());
        var d = saved.definition();
        var p = goal.value();
        if (!day.equals(d.period().atEndOfMonth())
                || !d.metric().equals(p.metricKey())
                || d.scale() != 2
                || d.rounding() != java.math.RoundingMode.HALF_UP
                || !d.grouped()
                || !p.orgDimension().equals(d.groupKey())) {
            throw invalid();
        }
        if (d.scopeRef() == Reconciliation.Partition.PARTITION
                && (goal.members().size() != 1
                        || !saved.partition()
                                .equals(
                                        Hashing.sha256(
                                                "ONE:" + p.orgDimension() + ":" + p.orgId())))) {
            throw invalid();
        }
        if (v.state() != Reconciliation.RunState.MATCHED
                && v.state() != Reconciliation.RunState.MISMATCH) {
            throw invalid();
        }
    }

    Proof inspect(Scope who, BoundGoal goal, @Nullable LocalDate day) {
        var p = goal.value();
        var absent = new Proof(null, mandatory ? Control.PENDING : Control.NOT_REQUIRED);
        if (day == null || p.revision() == null || p.target() == null) {
            return absent;
        }
        var key = batch(who, goal);
        if (key == null) {
            return absent;
        }
        var proof =
                db.sql(
                                "SELECT data_through,run_id FROM goal_assurance WHERE tenant=? AND"
                                        + " plan_id=? AND rev=? AND org_id=? AND through_date=? AND"
                                        + " batch_ref=?")
                        .params(who.tenant(), p.planId(), p.revision(), p.orgId(), day, key)
                        .query((rs, n) ->
                                new Saved(rs.getObject(1, LocalDate.class), rs.getString(2)))
                        .optional();
        if (proof.isEmpty()) {
            return absent;
        }
        var saved = proof.get();
        var run = saved.run();
        if (run == null) {
            return new Proof(saved.day(), absent.control());
        }
        return new Proof(saved.day(), control(who, run));
    }

    private Control control(Scope who, String id) {
        try {
            var r = tasks.view(who, id);
            return switch (r.state()) {
                case MATCHED -> Control.MATCHED;
                case MISMATCH -> Control.MISMATCH;
                default -> Control.PENDING;
            };
        } catch (BiException unavailable) {
            return Control.PENDING;
        }
    }

    Proof common(Scope who, List<BoundGoal> goals, @Nullable LocalDate day) {
        var values = goals.stream().map(g -> inspect(who, g, day)).toList();
        if (values.stream().distinct().count() == 1) {
            return values.getFirst();
        }
        var control =
                values.stream().anyMatch(v -> v.control() == Control.MISMATCH)
                        ? Control.MISMATCH
                        : values.stream().anyMatch(v -> v.control() != Control.NOT_REQUIRED)
                                ? Control.PENDING
                                : Control.NOT_REQUIRED;
        return new Proof(null, control);
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_REQUEST, "请核对计划版本、冻结来源、截止日及同一范围的月度对账凭证");
    }
}

package io.staffos.app.intelligence;

import io.staffos.app.intelligence.ReconciliationQueries.Binding;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.reconcile.Reconciliation.Incomplete;
import io.staffos.reconcile.Reconciliation.ReconcileDefinition;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 对账定义不接受客户端指定的租户和核对人。每个版本只可由另一位复核人冻结一次。 */
@Service
public class ReconciliationBook {
    public record ReconcileSpec(
            String id,
            long rev,
            String owner,
            ReconcileDefinition definition,
            String state,
            @Nullable String frozenBy,
            @Nullable String attestation,
            boolean canFreeze,
            boolean current) {}

    public record ReconcileFreeze(long expectedRev, String sourceAttestation) {}

    public record ReconcileRevision(long expectedRev, ReconcileDefinition definition) {}

    public record ReconcileWorkspace(
            boolean reviewer,
            List<ReconciliationQueries.ReconcileSourceMetric> metrics,
            List<ReconcileSpec> specs) {}

    record Saved(
            String id,
            long rev,
            String owner,
            ReconcileDefinition definition,
            String state,
            @Nullable String frozenBy,
            @Nullable String attestation,
            String batch,
            String partition) {
        ReconcileSpec view(Scope scope, Binding current) {
            boolean same = batch.equals(current.batch()) && partition.equals(current.partition());
            return new ReconcileSpec(
                    id,
                    rev,
                    owner,
                    definition,
                    state,
                    frozenBy,
                    attestation,
                    same
                            && "DRAFT".equals(state)
                            && reviewer(scope)
                            && !owner.equals(scope.userId()),
                    same);
        }
    }

    private final ReconciliationQueries queries;
    private final JdbcClient db;
    private final JsonMapper json;

    public ReconciliationBook(ReconciliationQueries queries, JdbcClient db, JsonMapper json) {
        this.queries = queries;
        this.db = db;
        this.json = json;
    }

    static boolean reviewer(Scope scope) {
        return scope.isAdmin() || scope.hasRole("finance_reviewer");
    }

    static void require(Scope scope) {
        if (!reviewer(scope)
                && !scope.hasRole(Scope.DATA_STEWARD)
                && !scope.hasRole("reconciliation")) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "没有对账权限");
        }
    }

    public ReconcileWorkspace workspace(Scope scope) {
        require(scope);
        var list = new java.util.ArrayList<ReconcileSpec>();
        var rows =
                db.sql(
                                """
                                SELECT * FROM reconciliation_spec WHERE tenant=? AND (owner=? OR ?=TRUE)
                                ORDER BY created_at DESC,rev DESC
                                """)
                        .params(scope.tenant(), scope.userId(), reviewer(scope))
                        .query(this::saved)
                        .list();
        for (var saved : rows) {
            try {
                var check = queries.bind(saved.definition(), scope);
                if (check.partition().equals(saved.partition())) {
                    list.add(saved.view(scope, check));
                }
            } catch (Incomplete | BiException inaccessible) {
                // 无法读取两侧数据时，目录也不展示名称和历史状态。
            }
        }
        return new ReconcileWorkspace(reviewer(scope), queries.choices(scope), list);
    }

    static BiException missing() {
        return new BiException(ErrorCode.NOT_FOUND, "未找到可核对的记录");
    }

    private Saved saved(ResultSet row, int n) throws SQLException {
        return new Saved(
                row.getString("id"),
                row.getLong("rev"),
                row.getString("owner"),
                json.readValue(row.getString("definition"), ReconcileDefinition.class),
                row.getString("state"),
                row.getString("frozen_by"),
                row.getString("attestation"),
                row.getString("batch_ref"),
                row.getString("scope_ref"));
    }

    Saved get(Scope scope, String id, long rev) {
        require(scope);
        return db.sql(
                        "SELECT * FROM reconciliation_spec WHERE tenant=? AND id=? AND rev=? AND"
                                + " (owner=? OR ?=TRUE)")
                .params(scope.tenant(), id, rev, scope.userId(), reviewer(scope))
                .query(this::saved)
                .optional()
                .orElseThrow(ReconciliationBook::missing);
    }

    public ReconcileSpec create(Scope scope, ReconcileDefinition definition) {
        return save(scope, Ids.newId("rec"), 1, definition);
    }

    @Transactional
    public ReconcileSpec revise(Scope scope, String id, ReconcileRevision revision) {
        var saved = get(scope, id, revision.expectedRev());
        if (!saved.owner().equals(scope.userId())) {
            throw missing();
        }
        return save(scope, id, saved.rev() + 1, revision.definition());
    }

    private ReconcileSpec save(Scope scope, String id, long rev, ReconcileDefinition definition) {
        require(scope);
        if (definition == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请填写核对口径");
        }
        var check = bind(scope, definition);
        try {
            db.sql(
                            """
                            INSERT INTO reconciliation_spec (tenant,id,rev,owner,definition,state,batch_ref,scope_ref)
                            VALUES (?,?,?,?,?,'DRAFT',?,?)
                            """)
                    .params(
                            scope.tenant(),
                            id,
                            rev,
                            scope.userId(),
                            json.writeValueAsString(definition),
                            check.batch(),
                            check.partition())
                    .update();
        } catch (DuplicateKeyException duplicate) {
            throw conflict();
        }
        return get(scope, id, rev).view(scope, check);
    }

    private Binding bind(Scope scope, ReconcileDefinition definition) {
        try {
            return queries.bind(definition, scope);
        } catch (Incomplete incomplete) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST,
                    "请使用同单位、同范围、独立冻结的可加指标",
                    java.util.Map.of("reason", incomplete.getMessage()));
        }
    }

    @Transactional
    public ReconcileSpec freeze(Scope scope, String id, ReconcileFreeze freeze) {
        Saved previous = get(scope, id, freeze.expectedRev());
        if (!reviewer(scope) || previous.owner().equals(scope.userId())) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "需要另一位财务复核人确认来源和范围");
        }
        if (freeze.sourceAttestation() == null
                || !freeze.sourceAttestation().matches("[a-zA-Z0-9_.-]{3,80}")) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请填写独立报表的复核凭据编号");
        }
        var check = bind(scope, previous.definition());
        if (!previous.view(scope, check).canFreeze()) {
            throw conflict();
        }
        int n =
                db.sql(
                                """
                                UPDATE reconciliation_spec SET state='FROZEN', frozen_by=?,attestation=?,frozen_at=CURRENT_TIMESTAMP
                                WHERE tenant=? AND id=? AND rev=? AND state='DRAFT'
                                AND NOT EXISTS (SELECT 1 FROM reconciliation_spec s WHERE s.tenant=? AND s.id=? AND s.rev>?)
                                """)
                        .params(
                                scope.userId(),
                                freeze.sourceAttestation(),
                                scope.tenant(),
                                id,
                                previous.rev(),
                                scope.tenant(),
                                id,
                                previous.rev())
                        .update();
        if (n != 1) {
            throw conflict();
        }
        return get(scope, id, previous.rev()).view(scope, check);
    }

    public Binding authorized(Scope scope, String id, long rev) {
        var saved = get(scope, id, rev);
        if (!"FROZEN".equals(saved.state()) || saved.owner().equals(saved.frozenBy())) {
            throw conflict();
        }
        var check = bind(scope, saved.definition());
        if (!saved.partition().equals(check.partition())) {
            throw missing();
        }
        if (!saved.batch().equals(check.batch())) {
            throw conflict();
        }
        return check;
    }

    static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "口径、批次或版本已变化，请重新核对后创建新修订");
    }
}

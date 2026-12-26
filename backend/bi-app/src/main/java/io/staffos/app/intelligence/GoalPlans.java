package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.goal.GoalImport;
import io.staffos.goal.GoalTimeline;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 经营目标计划与发布。写操作按请求去重，所有再读取均按当前身份校验。 */
@Service
public class GoalPlans {
    public record Create(String month, String metricKey, String orgDimension) {}

    public record Plan(
            String planId,
            String month,
            String metricKey,
            String orgDimension,
            long lockRev,
            long headEvent,
            @Nullable Long openRev) {}

    public record Grant(
            String principalType,
            String principalId,
            String orgId,
            String permission,
            @Nullable Instant expiresAt) {}

    public record GrantChange(long expectedRev, List<Grant> grants) {}

    public record Preview(
            boolean valid,
            @Nullable String previewId,
            @Nullable Instant expiresAt,
            List<GoalImport.GoalIssue> errors,
            Map<String, BigDecimal> unallocated,
            GoalDirectory.GoalPreviewSummary summary) {}

    public record DraftRequest(
            long expectedRev,
            long expectedHead,
            String previewId,
            String sourceBatch,
            String reason) {}

    public record Revision(
            String planId,
            long revision,
            long workflowRev,
            String state,
            List<GoalImport.GoalLine> lines,
            Map<String, BigDecimal> unallocated,
            String kind,
            String reason,
            String sourceBatch) {}

    public record Command(long expectedRev, long expectedHead) {}

    public record CopyRequest(
            long expectedRev, long expectedHead, long sourceRev, String kind, String reason) {}

    public record Resolve(String planId, String orgId, String selector, @Nullable Instant asOf) {}

    public record GoalValue(
            String planId,
            String orgId,
            @Nullable Long revision,
            @Nullable Long eventNo,
            String month,
            String zone,
            String metricKey,
            String orgDimension,
            String caliberId,
            String currency,
            String unit,
            @com.fasterxml.jackson.annotation.JsonFormat(
                            shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
                    @Nullable BigDecimal target,
            @Nullable Instant effectiveAt,
            Map<LocalDate, BigDecimal> curve) {}

    public record BoundGoal(
            GoalValue value, String bindingDigest, String orgRev, List<String> members) {}

    private record Ref(String id, long rev) {}

    private record Saved(
            long rev,
            long workflow,
            long base,
            String state,
            String kind,
            String creator,
            @Nullable String submittedBy,
            String binding,
            String digest,
            String reason,
            String sourceBatch) {}

    private final JdbcClient db;
    private final Clock clock;
    private final GoalCatalog catalog;
    private final GoalRows rows;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public GoalPlans(
            JdbcClient db,
            Clock clock,
            GoalCatalog catalog,
            GoalRows rows,
            PlatformTransactionManager manager,
            JsonMapper json) {
        this.db = db;
        this.clock = clock;
        this.catalog = catalog;
        this.rows = rows;
        this.tx = new TransactionTemplate(manager);
        this.json = json;
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_REQUEST, "请核对计划范围、角色、金额和版本参数");
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "目标已变更、预检已失效或请求重复，请刷新后重试");
    }

    private static void require(boolean allowed) {
        if (!allowed) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "没有此目标操作权限");
        }
    }

    private static void ensure(boolean valid) {
        if (!valid) {
            throw invalid();
        }
    }

    private static boolean text(String value, int max) {
        return value != null
                && !value.isBlank()
                && value.length() <= max
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private <T> T write(
            Scope who,
            String operation,
            String key,
            Object input,
            Supplier<Ref> work,
            Function<Ref, T> read) {
        ensure(text(key, 100));
        String hash = Hashing.sha256(json.writeValueAsString(input));
        try {
            return Objects.requireNonNull(
                    tx.execute(status -> {
                        var previous = receipt(who, operation, key, hash);
                        if (previous != null) {
                            return read.apply(previous);
                        }
                        var result = work.get();
                        db.sql(
                                        """
                                        INSERT INTO goal_request(tenant,actor,operation,idempotency_key,payload_digest,plan_id,rev,created_at,expires_at)
                                        VALUES(?,?,?,?,?,?,?,?,?)
                                        """)
                                .params(
                                        who.tenant(),
                                        who.userId(),
                                        operation,
                                        key,
                                        hash,
                                        result.id(),
                                        result.rev(),
                                        Timestamp.from(clock.instant()),
                                        Timestamp.from(clock.instant().plus(1, ChronoUnit.DAYS)))
                                .update();
                        return read.apply(result);
                    }));
        } catch (DuplicateKeyException | BiException ex) {
            if (ex instanceof BiException exception && exception.code() != ErrorCode.CONFLICT) {
                throw exception;
            }
            var previous = receipt(who, operation, key, hash);
            if (previous == null) {
                throw conflict();
            }
            return read.apply(previous);
        }
    }

    private @Nullable Ref receipt(Scope who, String operation, String key, String digest) {
        return db.sql(
                        "SELECT plan_id,rev,payload_digest FROM goal_request WHERE tenant=? AND"
                                + " actor=? AND operation=? AND idempotency_key=?")
                .params(who.tenant(), who.userId(), operation, key)
                .query((rs, n) -> {
                    if (!rs.getString(3).equals(digest)) {
                        throw conflict();
                    }
                    return new Ref(rs.getString(1), rs.getLong(2));
                })
                .optional()
                .orElse(null);
    }

    private Plan plan(ResultSet rs, int row) throws SQLException {
        if (!clock.getZone().getId().equals(rs.getString("business_zone"))) {
            throw conflict();
        }
        return new Plan(
                rs.getString("plan_id"),
                YearMonth.from(rs.getObject("month_start", LocalDate.class)).toString(),
                rs.getString("metric_key"),
                rs.getString("org_system"),
                rs.getLong("lock_rev"),
                rs.getLong("head_event"),
                rs.getObject("open_rev", Long.class));
    }

    Plan head(Scope who, String id, boolean lock) {
        return db.sql(
                        "SELECT * FROM goal_plan WHERE tenant=? AND plan_id=?"
                                + (lock ? " FOR UPDATE" : ""))
                .params(who.tenant(), id)
                .query(this::plan)
                .optional()
                .orElseThrow(GoalCatalog::hidden);
    }

    boolean has(Scope who, String id, String org, String role) {
        return db.sql(
                        """
                        SELECT principal_type,principal_id,permission FROM goal_grant
                        WHERE tenant=? AND plan_id=? AND (org_id='*' OR org_id=?) AND (expires_at IS NULL OR expires_at>?)
                        """)
                .params(who.tenant(), id, org, Timestamp.from(clock.instant()))
                .query((rs, n) -> {
                    var perm = rs.getString(3);
                    String principal = rs.getString(2);
                    boolean self =
                            "USER".equals(rs.getString(1))
                                    ? who.userId().equals(principal)
                                    : who.groups().contains(principal);
                    return self
                            && ("MANAGE".equals(perm) || "READ".equals(role) || perm.equals(role));
                })
                .list()
                .contains(true);
    }

    GoalCatalog.Binding full(Scope who, Plan plan, boolean review) {
        if (!has(who, plan.planId(), "*", review ? "REVIEW" : "MANAGE")) {
            throw GoalCatalog.hidden();
        }
        require(who.isAdmin() || who.hasRole(review ? "finance_reviewer" : Scope.DATA_STEWARD));
        var b = catalog.require(who, plan.metricKey(), plan.orgDimension());
        b.requireFull();
        return b;
    }

    private Plan adminRead(Scope who, Ref ref) {
        var p = head(who, ref.id(), false);
        full(who, p, false);
        return p;
    }

    /** 计划管理目录只列可管理或完整审核的计划，单组织查看经 resolve。 */
    public List<Plan> list(Scope who) {
        var out = new ArrayList<Plan>();
        for (var p :
                db.sql(
                                "SELECT * FROM goal_plan WHERE tenant=? AND business_zone=? ORDER"
                                        + " BY month_start DESC,plan_id")
                        .params(who.tenant(), clock.getZone().getId())
                        .query(this::plan)
                        .list()) {
            try {
                boolean review =
                        !(who.isAdmin() || who.hasRole(Scope.DATA_STEWARD))
                                || !has(who, p.planId(), "*", "MANAGE");
                full(who, p, review);
                out.add(p);
            } catch (BiException ignored) {
                // 过滤角色、指标或组织范围已变化的计划。
            }
        }
        return List.copyOf(out);
    }

    public Plan create(Scope who, Create input, String key) {
        require(who.isAdmin());
        ensure(
                input != null
                        && text(input.month(), 7)
                        && input.month().matches("[1-9][0-9]{3}-(?:0[1-9]|1[0-2])")
                        && text(input.metricKey(), 128)
                        && text(input.orgDimension(), 128));
        return write(
                who,
                "create",
                key,
                input,
                () -> {
                    catalog.require(who, input.metricKey(), input.orgDimension()).requireFull();
                    String id = Ids.newId("goal");
                    db.sql(
                                    """
                                    INSERT INTO goal_plan(tenant,plan_id,scenario,month_start,metric_key,org_system,business_zone,currency,lock_rev,head_event)
                                    VALUES(?,?,'OPERATING',?,?,?,?,'CNY',1,0)
                                    """)
                            .params(
                                    who.tenant(),
                                    id,
                                    YearMonth.parse(input.month()).atDay(1),
                                    input.metricKey(),
                                    input.orgDimension(),
                                    clock.getZone().getId())
                            .update();
                    addGrant(who, id, new Grant("USER", who.userId(), "*", "MANAGE", null), 1);
                    return new Ref(id, 0);
                },
                ref -> adminRead(who, ref));
    }

    private void addGrant(Scope who, String id, Grant g, long rev) {
        var until = g.expiresAt();
        db.sql(
                        """
                        INSERT INTO goal_grant(tenant,plan_id,principal_type,principal_id,org_id,permission,expires_at,rev)
                        VALUES(?,?,?,?,?,?,?,?)
                        """)
                .params(
                        who.tenant(),
                        id,
                        g.principalType(),
                        g.principalId(),
                        g.orgId(),
                        g.permission())
                .param(until == null ? null : Timestamp.from(until))
                .param(rev)
                .update();
    }

    public Plan grant(Scope who, String id, GrantChange change, String key) {
        require(who.isAdmin());
        ensure(
                change != null
                        && change.grants() != null
                        && !change.grants().isEmpty()
                        && change.grants().size() <= 1000);
        return write(
                who,
                "grant",
                key,
                List.of(id, change),
                () -> {
                    var p = head(who, id, true);
                    var b = full(who, p, false);
                    if (change.expectedRev() != p.lockRev()) {
                        throw conflict();
                    }
                    boolean retained = false;
                    for (Grant g : change.grants()) {
                        if (g == null) {
                            throw invalid();
                        }
                        ensure(
                                text(g.principalId(), 128)
                                        && ("USER".equals(g.principalType())
                                                || "GROUP".equals(g.principalType())));
                        boolean read = "READ".equals(g.permission());
                        ensure(
                                read
                                        || "MANAGE".equals(g.permission())
                                        || "REVIEW".equals(g.permission()));
                        ensure(
                                "*".equals(g.orgId())
                                        || read
                                                && GoalImport.validCode(g.orgId())
                                                && b.members().contains(g.orgId()));
                        var expiry = g.expiresAt();
                        ensure(expiry == null || expiry.isAfter(clock.instant()));
                        if (g.equals(new Grant("USER", who.userId(), "*", "MANAGE", null))) {
                            retained = true;
                        }
                    }
                    ensure(retained);
                    db.sql("DELETE FROM goal_grant WHERE tenant=? AND plan_id=?")
                            .params(who.tenant(), id)
                            .update();
                    for (Grant g : change.grants()) {
                        addGrant(who, id, g, p.lockRev() + 1);
                    }
                    db.sql("UPDATE goal_plan SET lock_rev=lock_rev+1 WHERE tenant=? AND plan_id=?")
                            .params(who.tenant(), id)
                            .update();
                    return new Ref(id, 0);
                },
                ref -> adminRead(who, ref));
    }

    private String proof(Scope who, GoalCatalog.Binding b, GoalImport.Batch batch) {
        return Hashing.sha256(
                who.permissionFingerprint() + "|" + b.digest() + "|" + batch.digest());
    }

    @Transactional
    public Preview preview(Scope who, String id, byte[] lines, byte @Nullable [] curve) {
        var p = head(who, id, false);
        var b = full(who, p, false);
        var batch = GoalFiles.parse(YearMonth.parse(p.month()), b.members(), lines, curve);
        if (!batch.valid()) {
            return new Preview(
                    false, null, null, batch.errors(), Map.of(), GoalDirectory.summary(batch));
        }
        var until = clock.instant().plus(10, ChronoUnit.MINUTES);
        String token = Ids.newId("preview");
        db.sql("DELETE FROM goal_preview WHERE tenant=? AND expires_at<=?")
                .params(who.tenant(), Timestamp.from(clock.instant()))
                .update();
        db.sql(
                        "INSERT INTO"
                            + " goal_preview(tenant,plan_id,preview_id,actor,lock_rev,digest,expires_at)"
                            + " VALUES(?,?,?,?,?,?,?)")
                .params(
                        who.tenant(),
                        id,
                        token,
                        who.userId(),
                        p.lockRev(),
                        proof(who, b, batch),
                        Timestamp.from(until))
                .update();
        return new Preview(
                true, token, until, List.of(), batch.unallocated(), GoalDirectory.summary(batch));
    }

    public Revision importDraft(
            Scope who,
            String id,
            DraftRequest request,
            byte[] lines,
            byte @Nullable [] curve,
            String key) {
        ensure(
                request != null
                        && text(request.previewId(), 40)
                        && GoalImport.validCode(request.sourceBatch())
                        && text(request.reason(), 256));
        var p = head(who, id, false);
        var b = full(who, p, false);
        var batch = GoalFiles.parse(YearMonth.parse(p.month()), b.members(), lines, curve);
        ensure(batch.valid());
        return write(
                who,
                "import",
                key,
                List.of(id, request, batch.digest()),
                () -> {
                    var current = head(who, id, true);
                    var bound = full(who, current, false);
                    expected(current, request.expectedRev(), request.expectedHead());
                    int matched =
                            db.sql(
                                            """
                                            DELETE FROM goal_preview WHERE tenant=? AND plan_id=? AND preview_id=? AND actor=?
                                            AND lock_rev=? AND digest=? AND expires_at>?
                                            """)
                                    .params(
                                            who.tenant(),
                                            id,
                                            request.previewId(),
                                            who.userId(),
                                            current.lockRev(),
                                            proof(who, bound, batch),
                                            Timestamp.from(clock.instant()))
                                    .update();
                    if (matched != 1) {
                        throw conflict();
                    }
                    var digest = Hashing.sha256(bound.digest() + "|" + batch.digest());
                    var repeated =
                            db.sql(
                                            "SELECT COUNT(*) FROM goal_revision WHERE tenant=? AND"
                                                    + " plan_id=? AND content_digest=? AND"
                                                    + " state='PUBLISHED' AND kind='SET'")
                                    .params(who.tenant(), id, digest)
                                    .query(Long.class)
                                    .single();
                    if (repeated > 0) {
                        throw conflict();
                    }
                    long rev =
                            start(
                                    who,
                                    current,
                                    bound,
                                    digest,
                                    "SET",
                                    request.sourceBatch(),
                                    request.reason());
                    rows.write(who, id, rev, batch, bound.orgRev());
                    return new Ref(id, rev);
                },
                ref -> revision(who, id, ref.rev()));
    }

    private static void expected(Plan p, long rev, long head) {
        if (p.lockRev() != rev || p.headEvent() != head || p.openRev() != null) {
            throw conflict();
        }
    }

    private long start(
            Scope who,
            Plan p,
            GoalCatalog.Binding binding,
            String digest,
            String kind,
            String source,
            String reason) {
        String id = p.planId();
        long rev =
                db.sql(
                                "SELECT COALESCE(MAX(rev),0)+1 FROM goal_revision WHERE tenant=?"
                                        + " AND plan_id=?")
                        .params(who.tenant(), id)
                        .query(Long.class)
                        .single();
        int updated =
                db.sql(
                                """
                                UPDATE goal_plan SET lock_rev=lock_rev+1,open_rev=?
                                WHERE tenant=? AND plan_id=? AND lock_rev=? AND open_rev IS NULL
                                """)
                        .params(rev, who.tenant(), id, p.lockRev())
                        .update();
        if (updated != 1) {
            throw conflict();
        }
        db.sql(
                        """
                        INSERT INTO goal_revision(tenant,plan_id,rev,base_event,kind,state,workflow_rev,caliber_id,dataset_ref,
                            binding_digest,org_rev,source_batch,content_digest,creator,reason)
                        VALUES(?,?,?,?,?,'DRAFT',1,?,?,?,?,?,?,?,?)
                        """)
                .params(
                        who.tenant(),
                        id,
                        rev,
                        p.headEvent(),
                        kind,
                        binding.caliber(),
                        binding.dataset(),
                        binding.digest(),
                        binding.orgRev(),
                        source,
                        digest,
                        who.userId(),
                        reason)
                .update();
        log(who, id, rev, 1, "create", digest);
        return rev;
    }

    private void log(Scope who, String id, long rev, long workflow, String command, String digest) {
        db.sql(
                        """
                        INSERT INTO goal_review(tenant,plan_id,rev,seq,operation,actor,reviewed_at,workflow_rev,content_digest)
                        VALUES(?,?,?,?,?,?,?,?,?)
                        """)
                .params(
                        who.tenant(),
                        id,
                        rev,
                        workflow,
                        command,
                        who.userId(),
                        Timestamp.from(clock.instant()),
                        workflow,
                        digest)
                .update();
    }

    private Saved saved(Scope who, String id, long rev) {
        return db.sql("SELECT * FROM goal_revision WHERE tenant=? AND plan_id=? AND rev=?")
                .params(who.tenant(), id, rev)
                .query((rs, n) ->
                        new Saved(
                                rev,
                                rs.getLong("workflow_rev"),
                                rs.getLong("base_event"),
                                rs.getString("state"),
                                rs.getString("kind"),
                                rs.getString("creator"),
                                rs.getString("submitted_by"),
                                rs.getString("binding_digest"),
                                rs.getString("content_digest"),
                                rs.getString("reason"),
                                rs.getString("source_batch")))
                .optional()
                .orElseThrow(GoalCatalog::hidden);
    }

    public Revision revision(Scope who, String id, long rev) {
        var p = head(who, id, false);
        boolean review =
                !(who.isAdmin() || who.hasRole(Scope.DATA_STEWARD)) || !has(who, id, "*", "MANAGE");
        var b = full(who, p, review);
        var s = saved(who, id, rev);
        if (!b.digest().equals(s.binding())) {
            throw conflict();
        }
        var items = rows.lines(who, id, rev);
        return new Revision(
                id,
                rev,
                s.workflow(),
                s.state(),
                items,
                GoalRows.residue(items),
                s.kind(),
                s.reason(),
                s.sourceBatch());
    }

    /** 从历史发布版本复制新候选，不允许回写旧版本的内容。 */
    public Revision copy(Scope who, String id, CopyRequest input, String key) {
        ensure(
                input != null
                        && text(input.reason(), 256)
                        && ("WITHDRAW".equals(input.kind()) || "SET".equals(input.kind())));
        full(who, head(who, id, false), false);
        return write(
                who,
                "copy",
                key,
                List.of(id, input),
                () -> {
                    var p = head(who, id, true);
                    var b = full(who, p, false);
                    expected(p, input.expectedRev(), input.expectedHead());
                    var s = saved(who, id, input.sourceRev());
                    if (!"SET".equals(s.kind())
                            || !"PUBLISHED".equals(s.state())
                            || !s.binding().equals(b.digest())) {
                        throw conflict();
                    }
                    var active =
                            GoalTimeline.select(
                                    rows.events(who, id), "CURRENT", null, clock.instant());
                    boolean current =
                            active.isPresent() && active.get().revision() == input.sourceRev();
                    if (current != "WITHDRAW".equals(input.kind())) {
                        throw conflict();
                    }
                    long rev =
                            start(
                                    who,
                                    p,
                                    b,
                                    s.digest(),
                                    input.kind(),
                                    s.sourceBatch(),
                                    input.reason());
                    rows.copy(who, id, rev, input.sourceRev());
                    return new Ref(id, rev);
                },
                ref -> revision(who, id, ref.rev()));
    }

    private static String transition(Scope who, Saved s, String command) {
        boolean review = "approve".equals(command) || "reject".equals(command);
        if (review) {
            require(!who.userId().equals(s.creator()) && !who.userId().equals(s.submittedBy()));
        }
        return switch (s.state() + "/" + command) {
            case "DRAFT/submit" -> "SUBMITTED";
            case "DRAFT/cancel", "APPROVED/cancel" -> "CANCELLED";
            case "SUBMITTED/recall" -> {
                require(who.userId().equals(s.submittedBy()));
                yield "CANCELLED";
            }
            case "SUBMITTED/approve" -> "APPROVED";
            case "SUBMITTED/reject" -> "REJECTED";
            case "APPROVED/publish" -> {
                require(who.isAdmin());
                yield "PUBLISHED";
            }
            default -> throw conflict();
        };
    }

    public Revision command(
            Scope who, String id, long rev, String command, Command input, String key) {
        ensure(input != null && text(command, 20));
        if ("publish".equals(command)) {
            require(who.isAdmin());
        }
        full(who, head(who, id, false), "approve".equals(command) || "reject".equals(command));
        return write(
                who,
                "command",
                key,
                List.of(id, rev, command, input),
                () -> {
                    var p = head(who, id, true);
                    var b = full(who, p, "approve".equals(command) || "reject".equals(command));
                    var s = saved(who, id, rev);
                    if (!Objects.equals(p.openRev(), rev)
                            || s.workflow() != input.expectedRev()
                            || s.base() != p.headEvent()
                            || input.expectedHead() != p.headEvent()
                            || !s.binding().equals(b.digest())) {
                        throw conflict();
                    }
                    String next = transition(who, s, command);
                    int updated =
                            db.sql(
                                            """
                                            UPDATE goal_revision SET state=?,workflow_rev=workflow_rev+1,
                                              submitted_by=CASE WHEN ?='submit' THEN ? ELSE submitted_by END,
                                              approved_by=CASE WHEN ?='approve' THEN ? ELSE approved_by END
                                            WHERE tenant=? AND plan_id=? AND rev=? AND workflow_rev=? AND state=?
                                            """)
                                    .params(
                                            next,
                                            command,
                                            who.userId(),
                                            command,
                                            who.userId(),
                                            who.tenant(),
                                            id,
                                            rev,
                                            s.workflow(),
                                            s.state())
                                    .update();
                    if (updated != 1) {
                        throw conflict();
                    }
                    long event = p.headEvent();
                    boolean published = "PUBLISHED".equals(next);
                    if (published) {
                        event++;
                        var at = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS));
                        db.sql(
                                        """
                                        INSERT INTO goal_event(tenant,plan_id,rev,event_no,kind,published_at,effective_at,actor,decision_ref)
                                        VALUES(?,?,?,?,?,?,?,?,?)
                                        """)
                                .params(
                                        who.tenant(),
                                        id,
                                        rev,
                                        event,
                                        s.kind(),
                                        at,
                                        at,
                                        who.userId(),
                                        s.workflow())
                                .update();
                    }
                    boolean closed =
                            published || "REJECTED".equals(next) || "CANCELLED".equals(next);
                    if (closed) {
                        db.sql(
                                        "UPDATE goal_plan SET"
                                                + " open_rev=NULL,lock_rev=lock_rev+1,head_event=?"
                                                + " WHERE tenant=? AND plan_id=?")
                                .params(event, who.tenant(), id)
                                .update();
                    }
                    log(who, id, rev, s.workflow() + 1, command, s.digest());
                    return new Ref(id, rev);
                },
                ref -> revision(who, id, ref.rev()));
    }

    public GoalValue resolve(Scope who, Resolve input) {
        return binding(who, input).value();
    }

    @Transactional(readOnly = true)
    public BoundGoal binding(Scope who, Resolve input) {
        if (input == null) {
            throw invalid();
        }
        ensure(
                text(input.planId(), 40)
                        && GoalImport.validCode(input.orgId())
                        && text(input.selector(), 20));
        String id = input.planId();
        String org = input.orgId();
        if (!has(who, id, org, "READ")) {
            throw GoalCatalog.hidden();
        }
        var p = head(who, id, false);
        var b = catalog.require(who, p.metricKey(), p.orgDimension());
        var events = rows.events(who, id);
        var selected = GoalTimeline.select(events, input.selector(), input.asOf(), clock.instant());
        var e = selected.orElse(null);
        List<String> members = List.of();
        Map<LocalDate, BigDecimal> curve = Map.of();
        BigDecimal amount = null;
        if (e != null) {
            var s = saved(who, id, e.revision());
            members = rows.members(who, id, e.revision(), org);
            if (!b.allowed().containsAll(members)) {
                throw GoalCatalog.hidden();
            }
            if (!s.binding().equals(b.digest())) {
                throw conflict();
            }
            if (!members.isEmpty()) {
                amount =
                        db.sql(
                                        "SELECT amount FROM goal_line WHERE tenant=? AND plan_id=?"
                                                + " AND rev=? AND org_id=?")
                                .params(who.tenant(), id, e.revision(), org)
                                .query(BigDecimal.class)
                                .single();
                curve = rows.curve(who, id, e.revision(), org);
            }
        }
        if (members.isEmpty()) {
            if (!b.allowed().contains(org)) {
                throw GoalCatalog.hidden();
            }
            members = List.of(org);
        }
        var value =
                new GoalValue(
                        id,
                        org,
                        e == null ? null : e.revision(),
                        e == null ? null : e.eventNo(),
                        p.month(),
                        clock.getZone().getId(),
                        b.metric(),
                        b.dimension(),
                        b.caliber(),
                        "CNY",
                        "元",
                        amount,
                        e == null ? null : e.effectiveAt(),
                        curve);
        return new BoundGoal(value, b.digest(), b.orgRev(), List.copyOf(members));
    }
}

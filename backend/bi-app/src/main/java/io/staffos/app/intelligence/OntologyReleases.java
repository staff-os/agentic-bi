package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.OntologyPaths.changed;
import static io.staffos.app.intelligence.OntologyPaths.hidden;

import io.staffos.app.intelligence.OntologyBundles.CandidateModel;
import io.staffos.app.intelligence.OntologyBundles.Manifest;
import io.staffos.app.intelligence.ReleaseChecks.CheckMode;
import io.staffos.app.intelligence.ReleaseChecks.OntologyCheckRequest;
import io.staffos.app.intelligence.ReleaseChecks.OntologySummary;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.reconcile.Reconciliation.Incomplete;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 发布包状态以数据库为准。审批固定校验结果，过期或依赖改变后不允许继续。 */
@Service
public class OntologyReleases {
    public enum Action {
        SUBMIT,
        APPROVE,
        REJECT,
        PUBLISH
    }

    public record OntologyDecision(long expectedRev, Action action, @Nullable String reason) {}

    public record OntologyReleaseView(
            String id,
            long rev,
            String state,
            Manifest manifest,
            long baseVersion,
            String author,
            @Nullable String submittedBy,
            @Nullable String reviewedBy,
            @Nullable String validation,
            @Nullable Long publishedVersion,
            @Nullable Instant publishedAt,
            boolean canReview) {}

    public record OntologyValidation(
            String id,
            String bundle,
            String state,
            CheckMode mode,
            Instant validUntil,
            @Nullable OntologySummary summary) {}

    private record CheckRow(
            OntologyValidation view,
            OntologyCheckRequest request,
            String actor,
            String access,
            String fingerprint) {}

    private final JdbcClient db;
    private final JsonMapper json;
    private final OntologyBundles bundles;
    private final OntologyGovernance governance;
    private final ReleaseChecks checker;
    private final OntologyPaths paths;
    private final QueryService queries;
    private final TransactionTemplate tx;
    private final ReleaseActor actors;
    private final ConcurrentHashMap<String, Thread> workers = new ConcurrentHashMap<>();

    private static final Duration TTL = Duration.ofHours(24);

    public OntologyReleases(
            JdbcClient db,
            JsonMapper json,
            OntologyBundles bundles,
            OntologyGovernance governance,
            ReleaseChecks checker,
            OntologyPaths paths,
            QueryService queries,
            TransactionTemplate tx,
            ReleaseActor actors) {
        this.db = db;
        this.json = json;
        this.bundles = bundles;
        this.governance = governance;
        this.checker = checker;
        this.paths = paths;
        this.queries = queries;
        this.tx = tx;
        this.actors = actors;
    }

    private static void key(String key) {
        if (key == null || !key.matches("[a-zA-Z0-9_.:-]{8,100}")) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请提供有效请求编号");
        }
    }

    private OntologyReleaseView read(ResultSet rs, int n) throws SQLException {
        var time = rs.getTimestamp("published_at");
        return new OntologyReleaseView(
                rs.getString("id"),
                rs.getLong("rev"),
                rs.getString("state"),
                json.readValue(rs.getString("manifest"), Manifest.class),
                rs.getLong("base_version"),
                rs.getString("author"),
                rs.getString("submitted_by"),
                rs.getString("reviewed_by"),
                rs.getString("validation_ref"),
                rs.getObject("published_rev", Long.class),
                time == null ? null : time.toInstant(),
                false);
    }

    private OntologyReleaseView find(Scope scope, String id) {
        OntologyCatalog.requireAccess(scope);
        return db.sql("SELECT * FROM ontology_release WHERE tenant=? AND id=?")
                .params(scope.tenant(), id)
                .query(this::read)
                .optional()
                .orElseThrow(OntologyPaths::hidden);
    }

    private CandidateModel current(Scope scope, OntologyReleaseView view, long rev) {
        if (view.rev() != rev) {
            throw changed();
        }
        var model = bundles.prepare(scope, view.manifest());
        if (model.before().version() != view.baseVersion()) {
            throw changed();
        }
        return model;
    }

    public List<OntologyReleaseView> list(Scope scope) {
        OntologyCatalog.requireAccess(scope);
        var rows =
                db.sql(
                                "SELECT * FROM ontology_release WHERE tenant=? ORDER BY created_at"
                                        + " DESC LIMIT 100")
                        .param(scope.tenant())
                        .query(this::read)
                        .list();
        var catalog = governance.catalog(scope);
        var ids =
                catalog.drafts().stream()
                        .map(OntologyGovernance.OntologyDraft::id)
                        .collect(java.util.stream.Collectors.toSet());
        return rows.stream()
                .filter(r -> r.manifest().members().stream().allMatch(p -> ids.contains(p.id())))
                .map(r -> present(scope, r))
                .toList();
    }

    private OntologyReleaseView present(Scope scope, OntologyReleaseView r) {
        boolean can = false;
        String state = r.state();
        if (!"PUBLISHED".equals(state) && !"REJECTED".equals(state)) {
            try {
                var model = current(scope, r, r.rev());
                can =
                        !r.author().equals(scope.userId())
                                && !scope.userId().equals(r.submittedBy())
                                && model.independent(scope.userId());
                if (r.validation() != null
                        && checkRow(scope, r.validation())
                                .view()
                                .validUntil()
                                .isBefore(Instant.now())) {
                    state = "STALE";
                }
            } catch (BiException stale) {
                state = "STALE";
            }
        }
        return new OntologyReleaseView(
                r.id(),
                r.rev(),
                state,
                r.manifest(),
                r.baseVersion(),
                r.author(),
                r.submittedBy(),
                r.reviewedBy(),
                r.validation(),
                r.publishedVersion(),
                r.publishedAt(),
                can);
    }

    public OntologyReleaseView create(Scope scope, Manifest manifest, String key) {
        key(key);
        OntologyCatalog.requireAccess(scope);
        String encoded = json.writeValueAsString(manifest);
        String hash = Hashing.sha256(encoded);
        var known =
                db.sql(
                                "SELECT * FROM ontology_release WHERE tenant=? AND author=? AND"
                                        + " request_key=?")
                        .params(scope.tenant(), scope.userId(), key)
                        .query(this::read)
                        .optional();
        if (known.isPresent()) {
            if (!known.get().manifest().equals(manifest)) {
                throw changed();
            }
            return present(scope, known.get());
        }
        var plan = bundles.prepare(scope, manifest);
        String id = Ids.newId("release");
        tx.executeWithoutResult(status -> {
            db.sql(
                            """
                            INSERT INTO ontology_release (tenant,id,rev,manifest,base_version,state,request_key,request_hash,author,created_at)
                            VALUES (?,?,1,?,?,'DRAFT',?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            id,
                            encoded,
                            plan.before().version(),
                            key,
                            hash,
                            scope.userId(),
                            Timestamp.from(Instant.now()))
                    .update();
            log(scope, id, 1, "DRAFT");
        });
        return present(scope, find(scope, id));
    }

    private void log(Scope scope, String id, long rev, String state) {
        db.sql(
                        "INSERT INTO"
                            + " ontology_release_event(tenant,bundle_id,rev,actor,state,happened_at)"
                            + " VALUES(?,?,?,?,?,?)")
                .params(
                        scope.tenant(),
                        id,
                        rev,
                        scope.userId(),
                        state,
                        Timestamp.from(Instant.now()))
                .update();
    }

    private static void changedIf(boolean condition) {
        if (condition) {
            throw changed();
        }
    }

    public OntologyValidation validate(
            Scope scope, String id, OntologyCheckRequest request, String key) {
        key(key);
        ReleaseChecks.authorize(scope, request);
        var bundle = find(scope, id);
        var hash = Hashing.sha256(id + "|" + json.writeValueAsString(request));
        var known =
                db.sql(
                                "SELECT run_id,request_hash FROM ontology_validation WHERE tenant=?"
                                        + " AND actor=? AND request_key=?")
                        .params(scope.tenant(), scope.userId(), key)
                        .query((r, n) -> {
                            changedIf(!hash.equals(r.getString("request_hash")));
                            return r.getString("run_id");
                        })
                        .optional();
        if (known.isPresent()) {
            return validation(scope, known.get());
        }
        changedIf(!List.of("DRAFT", "REVIEWABLE", "FAILED", "CANCELLED").contains(bundle.state()));
        var plan = current(scope, bundle, request.expectedRev());
        String fingerprint = checker.fingerprint(scope, plan, request);
        String run = Ids.newId("validate");
        long rev = bundle.rev() + 1;
        Instant now = Instant.now();
        tx.executeWithoutResult(status -> {
            changedIf(
                    db.sql(
                                            """
                                            UPDATE ontology_release SET rev=rev+1,state='VALIDATING',validation_ref=?
                                            WHERE tenant=? AND id=? AND rev=?
                                            """)
                                    .params(run, scope.tenant(), id, bundle.rev())
                                    .update()
                            != 1);
            db.sql(
                            """
                            INSERT INTO ontology_validation(tenant,run_id,bundle_id,bundle_rev,mode,actor,request_key,request_hash,
                                access_ref,state,created_at,valid_until,binding_ref,request_json)
                            VALUES(?,?,?,?,?,?,?,?,?,'RUNNING',?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            run,
                            id,
                            rev,
                            request.mode().name(),
                            scope.userId(),
                            key,
                            hash,
                            queries.accessFingerprint(scope),
                            Timestamp.from(now),
                            Timestamp.from(now.plus(TTL)),
                            fingerprint,
                            json.writeValueAsString(request))
                    .update();
            log(scope, id, rev, "VALIDATING");
        });
        Thread worker =
                Thread.ofVirtual()
                        .unstarted(() -> execute(scope, id, run, rev, plan, request, fingerprint));
        workers.put(run, worker);
        worker.start();
        return validation(scope, run);
    }

    private void execute(
            Scope scope,
            String id,
            String run,
            long rev,
            CandidateModel plan,
            OntologyCheckRequest request,
            String fingerprint) {
        OntologySummary summary;
        try {
            var original = queries.accessFingerprint(scope);
            Runnable check =
                    () -> {
                        changedIf(
                                Thread.currentThread().isInterrupted()
                                        || !"RUNNING".equals(checkRow(scope, run).view().state()));
                        paths.current(
                                actors.current(scope.tenant(), scope.userId()),
                                plan.before().version(),
                                original);
                    };
            check.run();
            summary = checker.run(scope, plan, request, check);
            check.run();
            changedIf(!fingerprint.equals(checker.fingerprint(scope, plan, request)));
        } catch (RuntimeException failure) {
            String reason =
                    failure instanceof BiException e
                            ? String.valueOf(e.details().getOrDefault("reason", e.code().name()))
                            : failure instanceof Incomplete i
                                    ? i.getMessage()
                                    : "VALIDATION_FAILED";
            summary =
                    new OntologySummary(
                            plan.members().size(),
                            0,
                            0,
                            0,
                            1,
                            0,
                            "NOT_COMPLETED",
                            List.of(),
                            reason);
        } finally {
            workers.remove(run);
        }
        finish(scope, id, run, rev, summary);
    }

    private void finish(
            Scope scope, String id, String run, long rev, @Nullable OntologySummary result) {
        String state =
                result == null ? "CANCELLED" : result.regressions() > 0 ? "FAILED" : "REVIEWABLE";
        tx.executeWithoutResult(status -> {
            int n =
                    db.sql(
                                    "UPDATE ontology_validation SET state=?,summary=?,finished_at=?"
                                            + " WHERE tenant=? AND run_id=? AND state='RUNNING'")
                            .params(
                                    state,
                                    result == null ? null : json.writeValueAsString(result),
                                    Timestamp.from(Instant.now()),
                                    scope.tenant(),
                                    run)
                            .update();
            if (n == 0) {
                return;
            }
            changedIf(
                    db.sql(
                                            "UPDATE ontology_release SET state=?,rev=rev+1 WHERE"
                                                    + " tenant=? AND id=? AND rev=? AND"
                                                    + " validation_ref=?")
                                    .params(state, scope.tenant(), id, rev, run)
                                    .update()
                            != 1);
            log(scope, id, rev + 1, state);
        });
    }

    private CheckRow checkRow(Scope scope, String id) {
        return db.sql("SELECT * FROM ontology_validation WHERE tenant=? AND run_id=?")
                .params(scope.tenant(), id)
                .query((r, n) -> {
                    String value = r.getString("summary");
                    var v =
                            new OntologyValidation(
                                    id,
                                    r.getString("bundle_id"),
                                    r.getString("state"),
                                    CheckMode.valueOf(r.getString("mode")),
                                    r.getTimestamp("valid_until").toInstant(),
                                    value == null
                                            ? null
                                            : json.readValue(value, OntologySummary.class));
                    return new CheckRow(
                            v,
                            json.readValue(r.getString("request_json"), OntologyCheckRequest.class),
                            r.getString("actor"),
                            r.getString("access_ref"),
                            r.getString("binding_ref"));
                })
                .optional()
                .orElseThrow(OntologyPaths::hidden);
    }

    public OntologyValidation validation(Scope scope, String id) {
        OntologyCatalog.requireAccess(scope);
        var row = checkRow(scope, id);
        var release = find(scope, row.view().bundle());
        if (!scope.isAdmin()
                && !row.actor().equals(scope.userId())
                && !release.author().equals(scope.userId())) {
            current(scope, release, release.rev());
        }
        var v = row.view();
        if (v.summary() != null && !row.access().equals(queries.accessFingerprint(scope))) {
            var s = Objects.requireNonNull(v.summary());
            return new OntologyValidation(
                    v.id(),
                    v.bundle(),
                    v.state(),
                    v.mode(),
                    v.validUntil(),
                    new OntologySummary(
                            s.assets(),
                            0,
                            0,
                            0,
                            s.regressions(),
                            s.review(),
                            "权限不同，明细已隐藏",
                            List.of(),
                            s.reason()));
        }
        return v;
    }

    public OntologyValidation cancel(Scope scope, String id) {
        OntologyCatalog.requireAccess(scope);
        var row = checkRow(scope, id);
        if (!scope.isAdmin() && !row.actor().equals(scope.userId())) {
            throw hidden();
        }
        var view = find(scope, row.view().bundle());
        changedIf(!"RUNNING".equals(row.view().state()) || !id.equals(view.validation()));
        finish(scope, view.id(), id, view.rev(), null);
        var worker = workers.get(id);
        if (worker != null) {
            worker.interrupt();
        }
        return validation(scope, id);
    }

    @Scheduled(fixedDelayString = "PT5M")
    public void expire() {
        var now = Instant.now();
        db.sql(
                        "UPDATE ontology_validation SET state='FAILED',finished_at=? WHERE"
                                + " state='RUNNING' AND created_at<?")
                .params(Timestamp.from(now), Timestamp.from(now.minus(Duration.ofMinutes(15))))
                .update();
        db.sql(
                        """
                        UPDATE ontology_release SET state='FAILED',rev=rev+1 WHERE state='VALIDATING' AND EXISTS
                        (SELECT 1 FROM ontology_validation v WHERE v.tenant=ontology_release.tenant AND v.run_id=ontology_release.validation_ref AND v.state='FAILED')
                        """)
                .update();
    }

    public OntologyReleaseView decide(Scope scope, String id, OntologyDecision decision) {
        return Objects.requireNonNull(tx.execute(status -> change(scope, id, decision)));
    }

    private OntologyReleaseView change(Scope scope, String id, OntologyDecision decision) {
        var r = find(scope, id);
        var plan = current(scope, r, decision.expectedRev());
        Action action = decision.action();
        if (action == null || r.validation() == null) {
            throw changed();
        }
        String expected =
                switch (action) {
                    case SUBMIT -> "REVIEWABLE";
                    case APPROVE, REJECT -> "SUBMITTED";
                    case PUBLISH -> "APPROVED";
                };
        changedIf(!expected.equals(r.state()));
        var evidence = checkRow(scope, r.validation());
        var request = evidence.request();
        if (action != Action.REJECT) {
            changedIf(
                    !"REVIEWABLE".equals(evidence.view().state())
                            || Instant.now().isAfter(evidence.view().validUntil()));
            var actor = actors.current(scope.tenant(), evidence.actor());
            changedIf(!queries.accessFingerprint(actor).equals(evidence.access()));
            changedIf(!checker.fingerprint(actor, plan, request).equals(evidence.fingerprint()));
        }
        if ((action == Action.APPROVE || action == Action.REJECT)
                && !present(scope, r).canReview()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "审批者不能是作者或提交者");
        }
        if (action == Action.PUBLISH) {
            var reviewer = actors.current(scope.tenant(), Objects.requireNonNull(r.reviewedBy()));
            OntologyCatalog.requireAccess(reviewer);
            if (!present(reviewer, r).canReview()) {
                throw changed();
            }
        }
        String state =
                switch (action) {
                    case SUBMIT -> "SUBMITTED";
                    case APPROVE -> "APPROVED";
                    case REJECT -> "REJECTED";
                    case PUBLISH -> "PUBLISHED";
                };
        if (decision.reason() != null
                && !Objects.requireNonNull(decision.reason()).matches("[A-Z_]{1,32}")) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "只接受复核原因类别");
        }
        String submit = action == Action.SUBMIT ? scope.userId() : r.submittedBy();
        String review =
                action == Action.APPROVE || action == Action.REJECT
                        ? scope.userId()
                        : r.reviewedBy();
        changedIf(
                db.sql(
                                        """
                                        UPDATE ontology_release SET rev=rev+1,state=?,submitted_by=?,reviewed_by=?,decision_code=?
                                         WHERE id=? AND tenant=? AND rev=? AND state=?
                                        """)
                                .params(
                                        state,
                                        submit,
                                        review,
                                        decision.reason(),
                                        id,
                                        scope.tenant(),
                                        r.rev(),
                                        expected)
                                .update()
                        != 1);
        if (action == Action.PUBLISH) {
            long version =
                    governance.install(
                            scope,
                            r.baseVersion(),
                            plan.members(),
                            Objects.requireNonNull(submit),
                            Objects.requireNonNull(review));
            for (var m : plan.members()) {
                var asset = m.asset();
                db.sql(
                                "INSERT INTO ontology_release_asset"
                                    + " (tenant,bundle_id,id,rev,previous_rev) VALUES (?,?,?,?,?)")
                        .params(
                                scope.tenant(),
                                id,
                                asset.id(),
                                asset.revision(),
                                plan.before()
                                        .ontologyAsset(asset.id())
                                        .map(io.staffos.semantic.model.OntologyAsset::revision)
                                        .orElse(null))
                        .update();
            }
            if (request.mode() == CheckMode.DATA) {
                certify(scope, r, plan, evidence);
            }
            db.sql(
                            "UPDATE ontology_release SET published_at=?,published_rev=? WHERE"
                                    + " tenant=? AND id=?")
                    .params(Timestamp.from(Instant.now()), version, scope.tenant(), id)
                    .update();
        }
        log(scope, id, r.rev() + 1, state);
        return find(scope, id);
    }

    private void certify(
            Scope scope, OntologyReleaseView release, CandidateModel plan, CheckRow evidence) {
        var now = Instant.now();
        for (var member : plan.members()) {
            var a = member.asset();
            var at = OntologyPaths.observed(a, evidence.request().observed());
            String binding = paths.binding(plan.after(), scope, a, true);
            db.sql(
                            "DELETE FROM ontology_certificate WHERE tenant=? AND id=? AND rev=? AND"
                                    + " observed=?")
                    .params(scope.tenant(), a.id(), a.revision(), at)
                    .update();
            db.sql(
                            """
                            INSERT INTO ontology_certificate(tenant,id,rev,observed,binding_ref,metrics_json,bundle_id,valid_until,issued_at)
                            VALUES(?,?,?,?,?,?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            a.id(),
                            a.revision(),
                            at,
                            binding,
                            json.writeValueAsString(a.metricRefs()),
                            release.id(),
                            Timestamp.from(evidence.view().validUntil()),
                            Timestamp.from(now))
                    .update();
        }
    }
}

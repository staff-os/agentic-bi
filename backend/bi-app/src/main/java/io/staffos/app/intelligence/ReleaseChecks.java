package io.staffos.app.intelligence;

import io.staffos.app.intelligence.OntologyBundles.CandidateModel;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.reconcile.Reconciliation;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** 试编译不取数。数据校验必须显式授权，使用冻结批次和另一人确认的财务口径。 */
@Component
public class ReleaseChecks {
    public enum CheckMode {
        COMPILE,
        DATA
    }

    public record OntologyCheckRequest(
            long expectedRev,
            CheckMode mode,
            @Nullable String observed,
            @Nullable String ledger,
            @Nullable Long ledgerRev) {}

    public record OntologySummary(
            int assets,
            int affected,
            int verified,
            int compiled,
            int regressions,
            int review,
            String comparison,
            List<String> changes,
            String reason) {
        public OntologySummary {
            changes = List.copyOf(changes);
        }
    }

    private final OntologyPaths paths;
    private final ImpactService impact;
    private final QueryService queries;
    private final ReconciliationBook book;
    private final ReconciliationQueries finance;

    public ReleaseChecks(
            OntologyPaths paths,
            ImpactService impact,
            QueryService queries,
            ReconciliationBook book,
            ReconciliationQueries finance) {
        this.paths = paths;
        this.impact = impact;
        this.queries = queries;
        this.book = book;
        this.finance = finance;
    }

    public String fingerprint(Scope scope, CandidateModel plan, OntologyCheckRequest check) {
        var refs = new ArrayList<String>();
        for (var member : plan.members()) {
            var a = member.asset();
            refs.add(paths.binding(plan.after(), scope, a, check.mode() == CheckMode.DATA));
            if (a.relation() != null && check.mode() == CheckMode.DATA) {
                refs.add(OntologyPaths.observed(a, check.observed()));
            }
        }
        if (check.ledger() != null) {
            var binding =
                    book.authorized(
                            scope, check.ledger(), Objects.requireNonNull(check.ledgerRev()));
            refs.add(binding.batch());
            refs.add(binding.partition());
        }
        return Hashing.sha256(refs.toString());
    }

    public OntologySummary run(
            Scope scope, CandidateModel plan, OntologyCheckRequest request, Runnable checkpoint) {
        var affected = new HashSet<String>();
        var metrics = new HashSet<String>();
        var changes = new ArrayList<String>();
        int reviewed = 0;
        int regressions = 0;
        int compiled = 0;
        var seen = new HashSet<String>();
        for (var member : plan.members()) {
            checkpoint.run();
            var a = member.asset();
            var old = plan.before().ontologyAsset(a.id());
            changes.add(
                    a.label()
                            + " · "
                            + old.map(o -> "v" + o.revision()).orElse("新增")
                            + " → v"
                            + a.revision()
                            + (member.rebound() ? "（更新引用）" : ""));
            old.ifPresent(o -> metrics.addAll(o.metricRefs()));
            metrics.addAll(a.metricRefs());
            if (a.dataset() != null && seen.add(a.dataset())) {
                var stats = assess(scope, affected, a);
                regressions += stats.regressions();
                reviewed += stats.reviewed();
            }
        }
        for (var key : metrics) {
            var q =
                    new SemanticQuery(
                            SemanticQuery.VERSION,
                            null,
                            List.of(SemanticQuery.MetricRef.of(key)),
                            List.of(),
                            List.of(),
                            null,
                            null,
                            null,
                            List.of(),
                            null,
                            null);
            queries.compile(q, plan.after(), scope);
            compiled++;
        }
        int verified = 0;
        for (var v : plan.before().verifiedQueries(scope.tenant())) {
            if (v.disabled() || v.metrics().stream().noneMatch(metrics::contains)) {
                continue;
            }
            checkpoint.run();
            var q = queries.parser().parse(v.query());
            if (!valid(q, plan.before(), scope)) {
                reviewed++;
                continue;
            }
            if (!valid(q, plan.after(), scope)) {
                regressions++;
            }
            verified++;
        }
        String comparison = "NOT_REQUESTED";
        if (request.mode() == CheckMode.DATA) {
            for (var member : plan.members()) {
                checkpoint.run();
                var asset = member.asset();
                String asOf =
                        asset.relation() != null
                                        && Objects.requireNonNull(asset.relation())
                                                        .timeBinding()
                                                        .mode()
                                                == OntologyAsset.Mode.AS_OF
                                ? request.observed()
                                : null;
                if (asset.relation() != null) {
                    paths.bind(plan.after(), scope, asset, asOf);
                }
                paths.validateData(plan.after(), scope, asset, asOf);
            }
            if (request.ledger() != null) {
                comparison = compare(scope, plan, request, checkpoint, metrics);
                if (!"MATCHED".equals(comparison)) {
                    regressions++;
                }
            }
        }
        return new OntologySummary(
                plan.members().size(),
                affected.size(),
                verified,
                compiled,
                regressions,
                reviewed,
                comparison,
                changes,
                regressions == 0 ? "OK" : "REGRESSION");
    }

    private record ImpactCounts(int regressions, int reviewed) {}

    private ImpactCounts assess(Scope scope, Set<String> affected, OntologyAsset a) {
        int regressions = 0;
        int reviewed = 0;
        var target = new ImpactService.ImpactTarget("dataset", a.dataset(), 0);
        var preview = impact.preview(scope, target);
        if (!preview.complete()) {
            throw OntologyPaths.changed();
        }
        var ids = preview.items().stream().map(ImpactService.ImpactItem::id).distinct().toList();
        affected.addAll(ids);
        for (int i = 0; i < ids.size(); i += 100) {
            var action =
                    new ImpactService.ImpactValidation(
                            target,
                            preview.previewId(),
                            ids.subList(i, Math.min(i + 100, ids.size())));
            for (var result : impact.validate(scope, action)) {
                if ("REGRESSION".equals(result.state())) {
                    regressions++;
                } else if (!"OK".equals(result.state())) {
                    reviewed++;
                }
            }
        }
        return new ImpactCounts(regressions, reviewed);
    }

    private boolean valid(SemanticQuery q, SemanticModel m, Scope scope) {
        try {
            queries.compile(q, m, scope);
            return true;
        } catch (BiException denied) {
            return false;
        }
    }

    private String compare(
            Scope scope,
            CandidateModel plan,
            OntologyCheckRequest request,
            Runnable checkpoint,
            Set<String> metrics) {
        String id = Objects.requireNonNull(request.ledger());
        long rev = Objects.requireNonNull(request.ledgerRev());
        var binding = book.authorized(scope, id, rev);
        var def = book.get(scope, id, rev).definition();
        if (!metrics.contains(def.metric())) {
            throw new Reconciliation.Incomplete("UNRELATED_METRIC");
        }
        var before = finance.compare(def, scope, binding, plan.before(), checkpoint);
        var after = finance.compare(def, scope, binding, plan.after(), checkpoint);
        return before.state() == Reconciliation.RunState.MATCHED
                        && after.state() == Reconciliation.RunState.MATCHED
                ? "MATCHED"
                : "REVIEW_REQUIRED";
    }

    public static void authorize(Scope scope, OntologyCheckRequest request) {
        if (request.mode() == null
                || (request.ledger() == null) != (request.ledgerRev() == null)
                || request.mode() == CheckMode.COMPILE
                        && (request.ledger() != null || request.observed() != null)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择校验方式并完整填写核对版本");
        }
        if (request.mode() == CheckMode.DATA && !scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "数据校验需要管理员确认");
        }
    }
}

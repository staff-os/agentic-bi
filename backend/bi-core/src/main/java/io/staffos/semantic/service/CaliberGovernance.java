package io.staffos.semantic.service;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.model.VerifiedQuery;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Caliber lifecycle: draft, review, active, retired. Active versions are read-only; a change is a
 * new draft. Activation makes the version the metric's default, marks verified queries that use the
 * metric for review, and keeps the previous default for rollback.
 */
public final class CaliberGovernance {
    private final SemanticRepository repository;
    private final List<DependentAssetProvider> assetProviders;

    public CaliberGovernance(
            SemanticRepository repository, List<DependentAssetProvider> assetProviders) {
        this.repository = repository;
        this.assetProviders = List.copyOf(assetProviders);
    }

    /**
     * What a change to a metric would touch.
     *
     * @param metric metric key
     * @param derivedMetrics metrics that depend on it
     * @param verifiedQueries ids of the verified queries in use that reference it, shared or of the
     *     asking tenant
     * @param assets dashboards, reports and subscriptions that use it
     */
    public record Impact(
            String metric,
            List<String> derivedMetrics,
            List<String> verifiedQueries,
            List<String> assets) {}

    /** Lists what depends on the metric, as far as the tenant may know. */
    public Impact impact(String metricKey, String tenant) {
        SemanticModel m = repository.forTenant(tenant);
        List<String> derived =
                m.metrics().stream()
                        .filter(x -> x.dependsOn().contains(metricKey))
                        .map(Metric::key)
                        .toList();
        List<String> vqs =
                m.verifiedQueries(tenant).stream()
                        .filter(q -> !q.disabled() && q.metrics().contains(metricKey))
                        .map(VerifiedQuery::id)
                        .sorted()
                        .toList();
        List<String> assets = new ArrayList<>();
        assetProviders.forEach(p -> assets.addAll(p.assetsUsing(metricKey, tenant)));
        return new Impact(metricKey, derived, vqs, assets);
    }

    /** Creates the next draft version of a metric's default caliber with new filters. */
    public MetricCaliber draftFromDefault(String metricKey, List<FieldFilter> filters, String why) {
        SemanticModel m = repository.current();
        Metric metric = metric(m, metricKey);
        MetricCaliber base =
                m.caliber(String.valueOf(metric.defaultCaliber()))
                        .orElseThrow(() ->
                                new BiException(
                                        ErrorCode.NOT_FOUND,
                                        metricKey + " has no default caliber"));
        int next =
                m.calibersOf(metricKey).stream().mapToInt(MetricCaliber::version).max().orElse(0)
                        + 1;
        MetricCaliber draft = base.nextDraft(next, filters, why);
        repository.update(b -> b.putCaliber(draft));
        return draft;
    }

    /** Moves a draft to review. */
    public MetricCaliber submit(String caliberId) {
        return transition(caliberId, CaliberStatus.DRAFT, CaliberStatus.REVIEW, null);
    }

    /**
     * Approves a version under review and makes it the default.
     *
     * @return the impact that was flagged (verified queries marked for review)
     */
    public Impact approve(String caliberId, Scope approver) {
        requireSteward(approver);
        MetricCaliber c = caliber(caliberId);
        if (c.status() != CaliberStatus.REVIEW) {
            throw new BiException(
                    ErrorCode.CONFLICT,
                    caliberId + " is " + c.status() + "; only review versions can be approved");
        }
        repository.requireEditable(Owned.METRIC, c.metric(), approver);
        Impact impact = impact(c.metric(), approver.tenant());
        MetricCaliber active = c.withStatus(CaliberStatus.ACTIVE, approver.userId());
        repository.update(b -> {
            b.putCaliber(active);
            SemanticModel cur = repository.current();
            b.putMetric(metric(cur, c.metric()).withDefaultCaliber(active.id()));
            for (VerifiedQuery q : cur.verifiedQueries()) {
                if (q.metrics().contains(c.metric())) {
                    b.putVerifiedQuery(q.flagged());
                }
            }
            return b;
        });
        return impact;
    }

    /** Retires a version. The current default cannot be retired. */
    public MetricCaliber retire(String caliberId, Scope by) {
        requireSteward(by);
        MetricCaliber c = caliber(caliberId);
        repository.requireEditable(Owned.METRIC, c.metric(), by);
        Metric metric = metric(repository.current(), c.metric());
        if (caliberId.equals(metric.defaultCaliber())) {
            throw new BiException(
                    ErrorCode.CONFLICT, caliberId + " is the default; activate another first");
        }
        MetricCaliber retired = c.withStatus(CaliberStatus.RETIRED, by.userId());
        repository.update(b -> b.putCaliber(retired));
        return retired;
    }

    /** Points the default back to the previous active version. */
    public MetricCaliber rollback(String metricKey, Scope by) {
        requireSteward(by);
        repository.requireEditable(Owned.METRIC, metricKey, by);
        SemanticModel m = repository.current();
        Metric metric = metric(m, metricKey);
        List<MetricCaliber> active =
                m.calibersOf(metricKey).stream()
                        .filter(c -> c.status() == CaliberStatus.ACTIVE)
                        .filter(c -> !c.id().equals(metric.defaultCaliber()))
                        .toList();
        if (active.isEmpty()) {
            throw new BiException(ErrorCode.CONFLICT, metricKey + " has no earlier active version");
        }
        MetricCaliber previous = active.get(active.size() - 1);
        repository.update(b -> b.putMetric(metric.withDefaultCaliber(previous.id())));
        return previous;
    }

    /** Rejects edits to anything but drafts: published versions are read-only. */
    public void assertEditable(String caliberId) {
        MetricCaliber c = caliber(caliberId);
        if (c.status() != CaliberStatus.DRAFT) {
            throw new BiException(
                    ErrorCode.CONFLICT,
                    caliberId + " is " + c.status() + " and read-only; create a new version",
                    Map.of("caliber", caliberId));
        }
    }

    private MetricCaliber transition(
            String caliberId, CaliberStatus from, CaliberStatus to, String by) {
        MetricCaliber c = caliber(caliberId);
        if (c.status() != from) {
            throw new BiException(
                    ErrorCode.CONFLICT, caliberId + " is " + c.status() + ", expected " + from);
        }
        MetricCaliber next = c.withStatus(to, by);
        repository.update(b -> b.putCaliber(next));
        return next;
    }

    private MetricCaliber caliber(String id) {
        return repository
                .current()
                .caliber(id)
                .orElseThrow(() ->
                        new BiException(ErrorCode.NOT_FOUND, "Caliber " + id + " does not exist"));
    }

    private static Metric metric(SemanticModel m, String key) {
        return m.metric(key)
                .orElseThrow(() ->
                        new BiException(ErrorCode.NOT_FOUND, "Metric " + key + " does not exist"));
    }

    private static void requireSteward(Scope scope) {
        if (!scope.hasRole(Scope.DATA_STEWARD) && !scope.isAdmin()) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED, "Only data stewards can approve calibers");
        }
    }
}

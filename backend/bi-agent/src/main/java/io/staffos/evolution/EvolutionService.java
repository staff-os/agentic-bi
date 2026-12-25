package io.staffos.evolution;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.ConflictArbiter;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Runs the evolution loop: detect → card (pending) → steward confirms → replay of verified queries
 * and submission to metric review (verifying) → another steward approves → active, with rollback.
 * Aliases go live on confirmation unless they would contradict an existing alias.
 *
 * <p>Once submitted, the caliber change belongs to metric management: a card only shows its state,
 * so approving, rejecting or rolling it back there is reflected here.
 */
public final class EvolutionService {
    private final SemanticRepository semantics;
    private final CaliberReviews reviews;
    private final SettlementCardStore cards;
    private final QueryService queries;
    private final Clock clock;
    private final SettlementDetector detector = new SettlementDetector();
    private final ConflictArbiter arbiter = new ConflictArbiter();

    public EvolutionService(
            SemanticRepository semantics,
            CaliberReviews reviews,
            SettlementCardStore cards,
            QueryService queries,
            Clock clock) {
        this.semantics = semantics;
        this.reviews = reviews;
        this.cards = cards;
        this.queries = queries;
        this.clock = clock;
    }

    /** Looks for settlements in a message of a conversation; returns the new pending cards. */
    public List<SettlementCard> observe(String sessionId, String message, Scope scope) {
        List<SettlementCard> created = new ArrayList<>();
        for (SettlementDetector.Detected d :
                detector.detect(message, semantics.current(scope), scope)) {
            SettlementCard card =
                    new SettlementCard(
                            Ids.newId("card"),
                            d.type(),
                            d.title(),
                            d.proposal(),
                            message,
                            scope.userId(),
                            CardStatus.PENDING,
                            null,
                            null,
                            null,
                            clock.instant().truncatedTo(ChronoUnit.MILLIS),
                            scope.tenant());
            cards.insert(card, sessionId);
            created.add(card);
        }
        return created;
    }

    /** The user's words go with their conversation. */
    public void forget(String sessionId, Scope scope) {
        cards.forgetEvidence(scope.tenant(), sessionId);
    }

    /** The cards of the caller's tenant, oldest first. */
    public List<SettlementCard> cards(Scope scope) {
        SemanticModel model = semantics.current(scope);
        return cards.list(scope.tenant()).stream().map(c -> shown(c, model)).toList();
    }

    public SettlementCard card(String id, Scope scope) {
        return cards.find(scope.tenant(), id)
                .map(c -> shown(c, semantics.current(scope)))
                .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "沉淀卡片 " + id + " 不存在"));
    }

    /** A steward accepts a card: aliases go live; caliber changes are replayed and submitted. */
    public SettlementCard confirm(String id, Scope steward) {
        requireSteward(steward);
        SettlementCard c = expect(id, CardStatus.PENDING, steward);
        return switch (c.type()) {
            case DIMENSION_VALUE_ALIAS -> applyAlias(c, steward);
            case METRIC_CALIBER -> replayAndSubmit(c, steward);
        };
    }

    /** Approves the caliber change under review, which its submitter cannot do. */
    public SettlementCard activate(String id, Scope steward) {
        requireSteward(steward);
        if (card(id, steward).status() == CardStatus.REVISED) {
            throw new BiException(ErrorCode.CONFLICT, "口径内容与卡片不一致，请在「待评审的指标变更」中核对后处理");
        }
        SettlementCard c = expect(id, CardStatus.VERIFYING, steward);
        reviews.approve(steward, text(c, "metric"), Objects.requireNonNull(c.caliber()));
        return card(id, steward);
    }

    /** Points the metric back to its previous caliber. */
    public SettlementCard rollback(String id, Scope steward) {
        requireSteward(steward);
        SettlementCard c = expect(id, CardStatus.ACTIVE, steward);
        if (c.type() != CardType.METRIC_CALIBER) {
            throw new BiException(ErrorCode.CONFLICT, "只有口径修改可以回滚");
        }
        String metric = text(c, "metric");
        String current =
                semantics.current(steward).metric(metric).map(Metric::defaultCaliber).orElse(null);
        if (!Objects.equals(current, c.caliber())) {
            throw new BiException(ErrorCode.CONFLICT, "这个指标已有更新的口径，请在指标详情中处理");
        }
        reviews.rollback(steward, metric, "撤销对话沉淀：" + c.title());
        return card(id, steward);
    }

    /** Turns down a pending card. A change under review is decided in metric management. */
    public SettlementCard reject(String id, Scope steward) {
        requireSteward(steward);
        SettlementCard c = card(id, steward);
        if (c.status() == CardStatus.VERIFYING
                || c.status() == CardStatus.REVISED
                || c.status() == CardStatus.DRAFT) {
            throw new BiException(ErrorCode.CONFLICT, "口径修改已提交评审，请在「待评审的指标变更」中处理");
        }
        if (c.status() != CardStatus.PENDING) {
            throw changed(c);
        }
        return save(c.decided(CardStatus.REJECTED, steward.userId(), null, null));
    }

    /** The card with the state of its caliber change, which metric management keeps. */
    private SettlementCard shown(SettlementCard c, SemanticModel model) {
        String caliber = c.caliber();
        if (c.status() != CardStatus.VERIFYING || caliber == null) {
            return c;
        }
        return switch (reviews.state(caliber)) {
            case REVIEW -> asDescribed(c, caliber, model) ? c : c.shown(CardStatus.REVISED);
            case DRAFT -> c.shown(CardStatus.DRAFT);
            case GONE -> c.shown(CardStatus.REJECTED);
            case APPROVED ->
                    c.shown(
                            rolledBack(model, text(c, "metric"), caliber)
                                    ? CardStatus.ROLLED_BACK
                                    : CardStatus.ACTIVE);
        };
    }

    /** Whether the version under review is still the change the card describes. */
    private boolean asDescribed(SettlementCard c, String caliber, SemanticModel model) {
        try {
            return reviews.computes(caliber, proposed(c, model));
        } catch (BiException e) {
            // 指标、数据集或维度已变化，卡片描述的修改不再成立。
            return false;
        }
    }

    /** Whether the metric went back to a version from before {@code caliber}. */
    private static boolean rolledBack(SemanticModel model, String metric, String caliber) {
        var current =
                model.metric(metric)
                        .map(Metric::defaultCaliber)
                        .flatMap(model::caliber)
                        .orElse(null);
        var proposed = model.caliber(caliber).orElse(null);
        return current != null && proposed != null && current.version() < proposed.version();
    }

    private SettlementCard applyAlias(SettlementCard c, Scope steward) {
        String dim = text(c, "dimension");
        String value = text(c, "value");
        String alias = text(c, "alias");
        semantics.requireEditable(Owned.DIMENSION, dim, steward);
        SemanticModel model = semantics.current(steward);
        if (model.dimension(dim).isEmpty()) {
            throw outdated("维度");
        }
        for (Dimension d : model.dimensions()) {
            var existing = d.findValue(alias);
            if (existing.isPresent() && !existing.get().value().equals(value)) {
                var outcome =
                        arbiter.decide(
                                new ConflictArbiter.Claim(alias, existing.get().value(), 1.0, true),
                                new ConflictArbiter.Claim(alias, value, 0.6, false));
                throw new BiException(
                        ErrorCode.CONFLICT,
                        "「" + alias + "」已是「" + existing.get().value() + "」的别名",
                        Map.of("arbiter", outcome.name()));
            }
        }
        // 先占用卡片再改语义模型：两人同时确认时，后一次不会重复发布。
        SettlementCard next = save(c.decided(CardStatus.ACTIVE, steward.userId(), null, null));
        semantics.update(b -> {
            Dimension d = semantics.current().dimension(dim).orElseThrow();
            return b.putDimension(d.withValueAlias(value, alias));
        });
        return next;
    }

    private SettlementCard replayAndSubmit(SettlementCard c, Scope steward) {
        String metricKey = text(c, "metric");
        semantics.requireEditable(Owned.METRIC, metricKey, steward);
        SemanticModel model = semantics.current(steward);
        MetricCaliber proposed = proposed(c, model);
        Metric metric = model.metric(metricKey).orElseThrow();
        ReplayReport trial = replay(model, metric, proposed, steward);
        String submitted =
                reviews.submit(steward, metricKey, proposed.filters(), "对话沉淀：" + c.title());
        ReplayReport report =
                new ReplayReport(submitted, trial.rows(), trial.maxAbsChange(), trial.incomplete());
        return save(c.decided(CardStatus.VERIFYING, steward.userId(), submitted, report));
    }

    /** The metric's current caliber with the card's condition added. */
    private static MetricCaliber proposed(SettlementCard c, SemanticModel model) {
        String metricKey = text(c, "metric");
        Metric metric = model.metric(metricKey).orElseThrow(() -> outdated("指标"));
        MetricCaliber base =
                model.caliber(String.valueOf(metric.defaultCaliber()))
                        .orElseThrow(() -> outdated("口径"));
        if (base.expression() != null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "复合指标没有自己的筛选条件，请修改组成它的指标");
        }
        Dataset ds = model.dataset(base.dataset()).orElseThrow(() -> outdated("数据集"));
        String dim = text(c, "dimension");
        Dataset.DatasetField field =
                ds.fieldForDimension(dim)
                        .orElseThrow(() ->
                                new BiException(
                                        ErrorCode.INCOMPATIBLE_GRAIN,
                                        "数据集「" + ds.name() + "」没有维度 " + dim));
        List<FieldFilter> filters = new ArrayList<>(base.filters());
        filters.add(new FieldFilter(field.key(), text(c, "op"), List.of(text(c, "value"))));
        int version =
                model.calibersOf(metricKey).stream()
                                .mapToInt(MetricCaliber::version)
                                .max()
                                .orElse(0)
                        + 1;
        return base.nextDraft(version, filters, c.title());
    }

    /**
     * Re-runs the metric's verified queries the tenant may see under the current and the candidate
     * caliber. Neither is published.
     */
    private ReplayReport replay(
            SemanticModel current, Metric metric, MetricCaliber candidate, Scope scope) {
        String metricKey = metric.key();
        SemanticModel trial =
                current.toBuilder()
                        .putCaliber(candidate.withStatus(CaliberStatus.ACTIVE, "replay"))
                        .putMetric(metric.withDefaultCaliber(candidate.id()))
                        .build();
        List<ReplayReport.Row> rows = new ArrayList<>();
        List<String> incomplete = new ArrayList<>();
        double max = 0;
        for (VerifiedQuery vq : current.verifiedQueries(scope.tenant())) {
            if (vq.disabled() || !vq.metrics().contains(metricKey)) {
                continue;
            }
            SemanticQuery q = queries.parser().parse(vq.query());
            QueryResult now = queries.allRows(q, current, scope);
            QueryResult then = queries.allRows(q, trial, scope);
            // 自带行数的问句（如前三名）取满即为完整。其他问句取不完时，合计没有意义。
            if (q.limit() == null && (now.truncated() || then.truncated())) {
                incomplete.add(vq.id());
                continue;
            }
            double before = total(now, metricKey);
            double after = total(then, metricKey);
            // 旧合计为 0 时算不出变化幅度，不能当作没有变化。
            Double change = before == 0 ? null : (after - before) / Math.abs(before);
            if (change != null) {
                max = Math.max(max, Math.abs(change));
            }
            rows.add(new ReplayReport.Row(vq.id(), vq.question(), before, after, change));
        }
        return new ReplayReport(candidate.id(), rows, max, incomplete);
    }

    private static double total(QueryResult r, String metric) {
        return r.rows().stream()
                .map(x -> x.get(metric))
                .filter(Number.class::isInstance)
                .mapToDouble(x -> ((Number) x).doubleValue())
                .sum();
    }

    private SettlementCard expect(String id, CardStatus status, Scope scope) {
        SettlementCard c = card(id, scope);
        if (c.status() != status) {
            throw changed(c);
        }
        return c;
    }

    /** Stores the decision on a pending card, unless somebody else decided first. */
    private SettlementCard save(SettlementCard next) {
        if (!cards.update(next, CardStatus.PENDING)) {
            throw changed(next);
        }
        return next;
    }

    private static BiException changed(SettlementCard c) {
        return new BiException(ErrorCode.CONFLICT, "卡片「" + c.title() + "」已被处理，请刷新后再试");
    }

    private static BiException outdated(String what) {
        return new BiException(ErrorCode.CONFLICT, "卡片引用的" + what + "已不存在，请驳回这张卡片");
    }

    private static String text(SettlementCard c, String key) {
        return String.valueOf(c.proposal().get(key));
    }

    private static void requireSteward(Scope scope) {
        if (!scope.hasRole(Scope.DATA_STEWARD) && !scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有数据管理员或平台管理员可以处理沉淀卡片");
        }
    }
}

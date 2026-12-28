package io.staffos.metrics;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.metrics.CaliberChange.Status;
import io.staffos.metrics.MetricNotifier.Notice;
import io.staffos.metrics.MetricNotifier.Recipient;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.CaliberText;
import io.staffos.semantic.service.DependentAssetProvider;
import io.staffos.semantic.service.DependentAssetProvider.AssetUse;
import io.staffos.semantic.service.SemanticModelException;
import io.staffos.semantic.service.SemanticModelValidator;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Transactional;

/**
 * Metric management: caliber changes from draft to approval, rollback, and composite metrics.
 * Approved versions are applied to the semantic layer and stored, so {@link #restore()} can put
 * them back after a restart.
 */
public class MetricService {
    private static final System.Logger LOG = System.getLogger(MetricService.class.getName());

    private final SemanticRepository semantics;
    private final MetricChangeStore store;
    private final MetricNotifier notifier;
    private final List<DependentAssetProvider> assets;
    private final Clock clock;
    private final Replayer replayer;
    private final MetricQueries queries;
    private final SemanticModelValidator validator = new SemanticModelValidator();

    public record VersionSwitch(
            String tenant, String metric, @Nullable Integer before, int after, boolean rollback) {}

    private final java.util.function.Consumer<VersionSwitch> switches;

    public MetricService(
            SemanticRepository semantics,
            QueryService queries,
            MetricChangeStore store,
            MetricNotifier notifier,
            List<DependentAssetProvider> assets,
            Clock clock) {
        this(semantics, queries, store, notifier, assets, clock, event -> {});
    }

    public MetricService(
            SemanticRepository semantics,
            QueryService queries,
            MetricChangeStore store,
            MetricNotifier notifier,
            List<DependentAssetProvider> assets,
            Clock clock,
            java.util.function.Consumer<VersionSwitch> switches) {
        this.switches = switches;
        this.semantics = semantics;
        this.store = store;
        this.notifier = notifier;
        this.assets = List.copyOf(assets);
        this.clock = clock;
        this.replayer = new Replayer(queries, clock);
        this.queries = new MetricQueries(semantics, store, this.assets, replayer);
    }

    /** Catalog, detail, trend and the review queue. */
    public MetricQueries read() {
        return queries;
    }

    // ---------------------------------------------------------------- drafts

    /** Starts a new version of a metric's caliber from {@code definition}. */
    public synchronized CaliberChange create(
            Scope scope, String key, Definition definition, String reason) {
        Access.requireSteward(scope);
        SemanticModel m = semantics.current(scope);
        Metric metric = visibleMetric(m, key, scope);
        if (Boolean.TRUE.equals(metric.offline())) {
            throw DefinitionCheck.invalid("指标已下线，请先恢复");
        }
        semantics.requireEditable(Owned.METRIC, key, scope);
        CaliberChange open = openChange(key);
        if (open != null) {
            throw new BiException(
                    ErrorCode.CONFLICT,
                    MetricQueries.known(open, m, scope)
                            ? "这个指标已有未完成的口径修改，请先处理它"
                            : "这个共用指标的口径正由其他租户修改，请稍后再试");
        }
        MetricCaliber current = MetricQueries.current(m, metric);
        String dataset = current == null ? "" : current.dataset();
        DefinitionCheck.change(m, metric, dataset, definition);
        int version = nextVersion(m, key);
        var now = now();
        CaliberChange c =
                new CaliberChange(
                        key + "@v" + version,
                        key,
                        version,
                        dataset,
                        definition,
                        DefinitionCheck.reason(reason),
                        Status.DRAFT,
                        scope.userId(),
                        now,
                        null,
                        null,
                        null,
                        null,
                        null,
                        now,
                        scope.tenant(),
                        null);
        store.insert(c);
        return c;
    }

    /** Edits a draft; only its author may. */
    public synchronized CaliberChange update(
            Scope scope, String key, int version, Definition definition, String reason) {
        CaliberChange c = mine(scope, key, version, Status.DRAFT);
        SemanticModel m = semantics.current(scope);
        DefinitionCheck.change(m, candidateMetric(m, c), c.dataset(), definition);
        CaliberChange next = c.edited(definition, DefinitionCheck.reason(reason), now());
        save(next, c);
        return next;
    }

    /** Deletes a draft; deleting the first draft of a new composite metric deletes the metric. */
    public synchronized void delete(Scope scope, String key, int version) {
        mine(scope, key, version, Status.DRAFT);
        store.delete(key + "@v" + version);
        store.composite(key).filter(d -> !d.active()).ifPresent(d -> store.deleteComposite(key));
    }

    /** Test-runs a draft or a version under review against the current caliber. */
    public Replay replay(Scope scope, String key, int version, @Nullable String dimension) {
        Access.requireSteward(scope);
        CaliberChange c = change(scope, key, version);
        if (!c.open()) {
            throw new BiException(
                    ErrorCode.CONFLICT, c.caliberId() + " 已" + label(c.status()) + "，不能试算");
        }
        return run(scope, c, dimension);
    }

    /** Submits a draft for review, test-running it and keeping the numbers for the reviewer. */
    public synchronized CaliberChange submit(
            Scope scope, String key, int version, @Nullable String dimension) {
        CaliberChange c = mine(scope, key, version, Status.DRAFT);
        SemanticModel m = semantics.current(scope);
        MetricCaliber current = m.metric(key).map(x -> MetricQueries.current(m, x)).orElse(null);
        var from = c.definition().effectiveFrom();
        boolean redated = current != null && from != null && !from.equals(current.effectiveFrom());
        if (current != null && same(current, proposed(c)) && !redated) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "新口径与当前口径没有变化，不能提交");
        }
        Replay run = run(scope, c, dimension);
        CaliberChange next = c.submitted(run, now());
        save(next, c);
        return next;
    }

    /** Takes a version under review back to draft; only its author may. */
    public synchronized CaliberChange withdraw(Scope scope, String key, int version) {
        CaliberChange c = mine(scope, key, version, Status.REVIEW);
        CaliberChange next = c.withdrawn(now());
        save(next, c);
        return next;
    }

    // ---------------------------------------------------------------- review

    /** Approves a version: it becomes the metric's caliber and everyone affected is told. */
    @Transactional
    public CaliberChange approve(Scope scope, String key, int version, @Nullable String comment) {
        CaliberChange proposal = reviewable(scope, key, version);
        SemanticModel before = semantics.current(scope);
        Metric old = before.metric(key).orElse(null);
        MetricCaliber replaced = old == null ? null : MetricQueries.current(before, old);
        CaliberChange c = proposal.approvedOn(LocalDate.now(clock), replaced);
        String metricName = apply(c, scope.userId());
        var now = now();
        CaliberChange next = c.decided(Status.ACTIVE, scope.userId(), blank(comment), now);
        save(next, c);
        store.savePointer(new DefaultPointer(key, c.caliberId(), scope.userId(), now, null));
        store.composite(key)
                .filter(d -> !d.active())
                .ifPresent(d -> store.saveComposite(d.activated()));
        SemanticModel after = semantics.current(scope);
        notify(
                scope,
                key,
                c.proposedBy(),
                new Notice(
                        "approved",
                        key,
                        metricName,
                        c.caliberId(),
                        replaced == null ? null : CaliberText.describe(replaced, after),
                        CaliberText.describe(proposed(c), after) + c.applies(),
                        c.reason(),
                        scope.userId(),
                        blank(comment)));
        switches.accept(
                new VersionSwitch(
                        scope.tenant(),
                        key,
                        replaced == null ? null : replaced.version(),
                        c.version(),
                        false));
        return next;
    }

    /** Rejects a version back to draft with the reviewer's comment. */
    public synchronized CaliberChange reject(Scope scope, String key, int version, String comment) {
        CaliberChange c = reviewable(scope, key, version);
        String why = blank(comment);
        if (why == null) {
            throw DefinitionCheck.invalid("驳回时请填写评审意见");
        }
        if (why.length() > DefinitionCheck.MAX_REASON) {
            throw DefinitionCheck.invalid("评审意见最多 " + DefinitionCheck.MAX_REASON + " 字");
        }
        CaliberChange next = c.decided(Status.DRAFT, scope.userId(), why, now());
        save(next, c);
        SemanticModel m = semantics.current(scope);
        String name = candidateMetric(m, c).name();
        notifier.notify(
                List.of(new Recipient(scope.tenant(), c.proposedBy())),
                new Notice(
                        "rejected",
                        key,
                        name,
                        c.caliberId(),
                        null,
                        CaliberText.describe(proposed(c), m),
                        c.reason(),
                        scope.userId(),
                        why));
        return next;
    }

    /** Goes back to the metric's previous active version. */
    @Transactional
    public MetricCaliber rollback(Scope scope, String key, String reason) {
        Access.requireSteward(scope);
        String why = DefinitionCheck.reason(reason);
        SemanticModel m = semantics.current(scope);
        Metric metric = visibleMetric(m, key, scope);
        if (Boolean.TRUE.equals(metric.offline())) {
            throw DefinitionCheck.invalid("指标已下线，请先恢复");
        }
        semantics.requireEditable(Owned.METRIC, key, scope);
        if (openChange(key) != null) {
            throw new BiException(ErrorCode.CONFLICT, "这个指标有未完成的口径修改，请先处理它再回滚");
        }
        MetricCaliber current = MetricQueries.current(m, metric);
        MetricCaliber previous =
                m.calibersOf(key).stream()
                        .filter(c -> c.status() == CaliberStatus.ACTIVE)
                        .filter(c -> current != null && c.version() < current.version())
                        .reduce((a, b) -> b)
                        .orElseThrow(() -> new BiException(ErrorCode.CONFLICT, "没有可以回滚到的更早版本"));
        semantics.update(b -> b.putMetric(metric.withDefaultCaliber(previous.id())));
        store.savePointer(new DefaultPointer(key, previous.id(), scope.userId(), now(), why));
        SemanticModel after = semantics.current(scope);
        notify(
                scope,
                key,
                null,
                new Notice(
                        "rolled_back",
                        key,
                        metric.name(),
                        previous.id(),
                        current == null ? null : CaliberText.describe(current, after),
                        CaliberText.describe(previous, after),
                        why,
                        scope.userId(),
                        null));
        switches.accept(
                new VersionSwitch(
                        scope.tenant(),
                        key,
                        current == null ? null : current.version(),
                        previous.version(),
                        true));
        return previous;
    }

    // ---------------------------------------------------------------- atomics

    /** Creates an atomic metric and submits its first version for review. */
    public synchronized CaliberChange createAtomic(
            Scope scope, NewAtomic req, @Nullable String dimension) {
        Access.requireSteward(scope);
        SemanticModel m = semantics.current(scope);
        CompositeDefinition d = atomic(scope, m, req);
        return submitNewMetric(
                scope, d, req.dataset(), requireAtomicDefinition(req), req.reason(), dimension);
    }

    /** Test-runs an unsaved atomic metric. */
    public Replay previewAtomic(Scope scope, NewAtomic req, @Nullable String dimension) {
        Access.requireSteward(scope);
        SemanticModel m = semantics.current(scope);
        CompositeDefinition d = atomic(scope, m, req);
        Definition def = requireAtomicDefinition(req);
        return previewNewMetric(scope, m, d, req.dataset(), def, dimension);
    }

    private CompositeDefinition atomic(Scope scope, SemanticModel m, NewAtomic req) {
        DefinitionCheck.identity(m, store, req.key(), req.name(), scope.tenant());
        if (req.dataset().isEmpty()) {
            throw DefinitionCheck.invalid("请选择来源数据集");
        }
        Dataset ds =
                m.dataset(req.dataset())
                        .filter(x -> SemanticSearch.visible(m, x.domain(), scope))
                        .orElseThrow(() ->
                                DefinitionCheck.invalid("来源数据集 " + req.dataset() + " 不存在或你没有权限查看"));
        DefinitionCheck.atomic(requireAtomicDefinition(req), ds);
        return new CompositeDefinition(
                req.key(),
                req.name(),
                req.synonyms(),
                req.description(),
                ds.domain(),
                req.unit(),
                req.format(),
                req.polarity(),
                scope.userId(),
                false,
                scope.userId(),
                now(),
                MetricType.ATOMIC,
                scope.tenant());
    }

    private static Definition requireAtomicDefinition(NewAtomic req) {
        if (req.definition() == null) {
            throw DefinitionCheck.invalid("请填写计算方式");
        }
        return req.definition();
    }

    /** 本体建议只能创建未送审的新指标草稿，不能修改已发布口径或触发试算。 */
    public synchronized CaliberChange draftAtomic(Scope scope, NewAtomic request) {
        Access.requireSteward(scope);
        var model = semantics.current(scope);
        var d = atomic(scope, model, request);
        return insertNewMetric(
                scope, d, request.dataset(), requireAtomicDefinition(request), request.reason());
    }

    private CaliberChange insertNewMetric(
            Scope scope, CompositeDefinition d, String dataset, Definition def, String reason) {
        String why = DefinitionCheck.reason(reason);
        store.saveComposite(d);
        var now = now();
        CaliberChange c =
                new CaliberChange(
                        d.key() + "@v1",
                        d.key(),
                        1,
                        dataset,
                        def,
                        why,
                        Status.DRAFT,
                        scope.userId(),
                        now,
                        null,
                        null,
                        null,
                        null,
                        null,
                        now,
                        scope.tenant(),
                        null);
        store.insert(c);
        return c;
    }

    private CaliberChange submitNewMetric(
            Scope scope,
            CompositeDefinition d,
            String dataset,
            Definition def,
            String reason,
            @Nullable String dimension) {
        CaliberChange c = insertNewMetric(scope, d, dataset, def, reason);
        Replay run;
        try {
            run = run(scope, c, dimension);
        } catch (RuntimeException e) {
            store.delete(c.caliberId());
            store.deleteComposite(d.key());
            throw e;
        }
        CaliberChange next = c.submitted(run, now());
        save(next, c);
        return next;
    }

    private Replay previewNewMetric(
            Scope scope,
            SemanticModel m,
            CompositeDefinition d,
            String dataset,
            Definition def,
            @Nullable String dimension) {
        MetricCaliber c = def.toCaliber(d.key(), 1, dataset, "", CaliberStatus.ACTIVE, null);
        SemanticModel candidate =
                candidate(m, b -> b.putMetric(d.toMetric(c.id(), def.expression())).putCaliber(c));
        if (dimension != null && candidate.dimension(dimension).isEmpty()) {
            throw DefinitionCheck.invalid("维度 " + dimension + " 不存在");
        }
        try {
            return replayer.compare(candidate, d.key(), null, c.id(), dimension, scope);
        } catch (BiException e) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "试算失败：" + e.getMessage(), e);
        }
    }

    // ---------------------------------------------------------------- composites

    /**
     * A new composite metric, whose first version goes straight to review.
     *
     * @param key metric key
     * @param name name
     * @param synonyms names users say
     * @param description definition in plain words
     * @param unit unit
     * @param format number, percent or currency
     * @param polarity which direction is good
     * @param expression arithmetic over atomic metric keys
     * @param reason why it is needed
     */
    public record NewComposite(
            String key,
            String name,
            List<String> synonyms,
            String description,
            String unit,
            String format,
            Polarity polarity,
            String expression,
            String reason) {

        public NewComposite {
            key = key == null ? "" : key.strip();
            name = name == null ? "" : name.strip();
            synonyms =
                    synonyms == null
                            ? List.of()
                            : synonyms.stream()
                                    .map(String::strip)
                                    .filter(x -> !x.isEmpty())
                                    .distinct()
                                    .toList();
            description = description == null ? "" : description.strip();
            unit = unit == null ? "" : unit.strip();
            format =
                    format == null || format.isBlank() ? "number" : format.toLowerCase(Locale.ROOT);
            polarity = polarity == null ? Polarity.HIGHER_BETTER : polarity;
            expression = expression == null ? "" : expression.strip();
            reason = reason == null ? "" : reason;
        }
    }

    /** Creates a composite metric and submits its first version for review. */
    public synchronized CaliberChange createComposite(
            Scope scope, NewComposite req, @Nullable String dimension) {
        Access.requireSteward(scope);
        SemanticModel m = semantics.current(scope);
        CompositeDefinition d = composite(scope, m, req);
        return submitNewMetric(
                scope, d, "", Definition.composite(req.expression()), req.reason(), dimension);
    }

    /** Test-runs an unsaved composite metric. */
    public Replay previewComposite(Scope scope, NewComposite req, @Nullable String dimension) {
        Access.requireSteward(scope);
        SemanticModel m = semantics.current(scope);
        CompositeDefinition d = composite(scope, m, req);
        return previewNewMetric(scope, m, d, "", Definition.composite(req.expression()), dimension);
    }

    private CompositeDefinition composite(Scope scope, SemanticModel m, NewComposite req) {
        DefinitionCheck.identity(m, store, req.key(), req.name(), scope.tenant());
        List<String> inputs;
        try {
            inputs = MetricExpression.metrics(req.expression());
        } catch (IllegalArgumentException e) {
            throw DefinitionCheck.invalid(String.valueOf(e.getMessage()));
        }
        String domain = "";
        for (String in : inputs) {
            Metric x =
                    m.metric(in)
                            .filter(y -> SemanticSearch.visible(m, y.domain(), scope))
                            .orElseThrow(
                                    () -> DefinitionCheck.invalid("表达式里的 " + in + " 不是你可见的指标"));
            if (x.type() != MetricType.ATOMIC) {
                throw DefinitionCheck.invalid("复合指标只能由原子指标组成；" + x.name() + " 不是原子指标");
            }
            domain = domain.isEmpty() ? x.domain() : domain;
        }
        return new CompositeDefinition(
                req.key(),
                req.name(),
                req.synonyms(),
                req.description(),
                domain,
                req.unit(),
                req.format(),
                req.polarity(),
                scope.userId(),
                false,
                scope.userId(),
                now(),
                MetricType.COMPOSITE,
                scope.tenant());
    }

    // ---------------------------------------------------------------- startup

    /**
     * Puts approved versions, platform-made composite metrics and current-caliber choices back on the
     * semantic layer. A record that no longer fits (its dataset is gone, YAML already has that
     * version) is skipped and logged; the rest load.
     *
     * @return how many records were applied
     */
    public synchronized int restore() {
        int applied = 0;
        List<CaliberChange> active =
                store.changes().stream()
                        .filter(c -> c.status() == Status.ACTIVE || c.status() == Status.RETIRED)
                        .sorted(java.util.Comparator.comparingInt(CaliberChange::version))
                        .toList();
        for (CaliberChange c : active) {
            if (semantics.current().caliber(c.caliberId()).isPresent()) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "Skipping stored caliber {0}: the model already has it",
                        c.caliberId());
                continue;
            }
            try {
                semantics.update(b -> {
                    CompositeDefinition d = store.composite(c.metric()).orElse(null);
                    if (d != null && semantics.current().metric(c.metric()).isEmpty()) {
                        b.putMetric(d.toMetric(c.caliberId(), c.definition().expression()))
                                .own(Owned.METRIC, d.key(), d.ownerFor(c, semantics.current()));
                    }
                    CaliberStatus s =
                            c.status() == Status.ACTIVE
                                    ? CaliberStatus.ACTIVE
                                    : CaliberStatus.RETIRED;
                    return b.putCaliber(c.caliber(s, c.reviewedBy()));
                });
                applied++;
            } catch (SemanticModelException | BiException e) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "Skipping stored caliber {0}: {1}",
                        c.caliberId(),
                        e.getMessage());
            }
        }
        for (DefaultPointer p : store.pointers()) {
            SemanticModel m = semantics.current();
            Metric metric = m.metric(p.metric()).orElse(null);
            boolean usable =
                    metric != null
                            && m.caliber(p.caliberId())
                                    .filter(c -> c.status() == CaliberStatus.ACTIVE)
                                    .isPresent();
            if (!usable) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "Skipping current caliber {0} of {1}: it is not available",
                        p.caliberId(),
                        p.metric());
                continue;
            }
            try {
                semantics.update(b -> b.putMetric(metric.withDefaultCaliber(p.caliberId())));
                applied++;
            } catch (SemanticModelException | BiException e) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "Skipping current caliber {0}: {1}",
                        p.caliberId(),
                        e.getMessage());
            }
        }
        return applied;
    }

    // ---------------------------------------------------------------- parts

    /** 在指定快照上模拟默认口径切换，不写回版本或通知。 */
    public SemanticModel impactCandidate(
            Scope scope, SemanticModel model, String key, int version) {
        Access.requireSteward(scope);
        CaliberChange change = change(scope, key, version);
        if (!change.open()) {
            throw new BiException(ErrorCode.CONFLICT, "请刷新口径版本");
        }
        Metric metric = candidateMetric(model, change);
        if (!SemanticSearch.visible(model, metric.domain(), scope)) {
            throw new BiException(ErrorCode.NOT_FOUND, "指标不可见");
        }
        MetricCaliber active = change.activeFor(scope.userId());
        return candidate(
                model, b -> b.putCaliber(active).putMetric(metric.withDefaultCaliber(active.id())));
    }

    private Replay run(Scope scope, CaliberChange c, @Nullable String dimension) {
        SemanticModel m = semantics.current(scope);
        Metric metric = candidateMetric(m, c);
        MetricCaliber current =
                m.metric(c.metric()).map(x -> MetricQueries.current(m, x)).orElse(null);
        MetricCaliber trial =
                c.definition()
                        .toCaliber(
                                c.metric(),
                                c.version(),
                                c.dataset(),
                                c.reason(),
                                CaliberStatus.ACTIVE,
                                null);
        Metric withTrial =
                m.metric(c.metric()).isPresent() ? metric : metric.withDefaultCaliber(trial.id());
        SemanticModel candidate = candidate(m, b -> b.putMetric(withTrial).putCaliber(trial));
        if (dimension != null && candidate.dimension(dimension).isEmpty()) {
            throw DefinitionCheck.invalid("维度 " + dimension + " 不存在");
        }
        try {
            return replayer.compare(
                    candidate,
                    c.metric(),
                    current == null ? null : current.id(),
                    trial.id(),
                    dimension,
                    scope);
        } catch (BiException e) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "试算失败：" + e.getMessage(), e);
        }
    }

    /** The model with {@code change} applied, validated but not published. */
    private SemanticModel candidate(
            SemanticModel m, java.util.function.UnaryOperator<SemanticModel.Builder> change) {
        SemanticModel next = change.apply(m.toBuilder()).build();
        try {
            validator.validate(next);
        } catch (SemanticModelException e) {
            throw DefinitionCheck.invalid(String.join("；", e.problems()));
        }
        return next;
    }

    /** Applies an approved version to the semantic layer; returns the metric's name. */
    private String apply(CaliberChange c, String approver) {
        MetricCaliber active = c.activeFor(approver);
        CompositeDefinition fresh =
                store.composite(c.metric()).filter(d -> !d.active()).orElse(null);
        try {
            SemanticModel next =
                    semantics.update(b -> {
                        SemanticModel cur = semantics.current();
                        Metric metric =
                                fresh != null && cur.metric(c.metric()).isEmpty()
                                        ? fresh.toMetric(active.id(), active.expression())
                                        : cur.metric(c.metric())
                                                .orElseThrow()
                                                .withDefaultCaliber(active.id());
                        b.putCaliber(active).putMetric(metric);
                        if (fresh != null && cur.metric(c.metric()).isEmpty()) {
                            b.own(Owned.METRIC, c.metric(), fresh.ownerFor(c, cur));
                        }
                        for (VerifiedQuery q : cur.verifiedQueries()) {
                            if (q.metrics().contains(c.metric())) {
                                b.putVerifiedQuery(q.flagged());
                            }
                        }
                        return b;
                    });
            return next.metric(c.metric()).map(Metric::name).orElse(c.metric());
        } catch (SemanticModelException e) {
            throw DefinitionCheck.invalid(String.join("；", e.problems()));
        }
    }

    private void notify(Scope scope, String key, @Nullable String proposer, Notice notice) {
        SemanticModel m = semantics.current(scope);
        Set<String> users = new LinkedHashSet<>();
        m.metric(key).ifPresent(x -> users.add(x.owner()));
        if (proposer != null) {
            users.add(proposer);
        }
        List<String> through = new ArrayList<>();
        through.add(key);
        m.metrics().stream()
                .filter(x -> x.dependsOn().contains(key))
                .forEach(x -> through.add(x.key()));
        for (String metric : through) {
            for (DependentAssetProvider p : assets) {
                for (AssetUse u : p.usesOf(metric)) {
                    if (u.tenant().equals(scope.tenant())) {
                        users.add(u.owner());
                    }
                }
            }
        }
        users.remove(scope.userId());
        users.removeIf(String::isBlank);
        if (!users.isEmpty()) {
            notifier.notify(
                    users.stream().map(u -> new Recipient(scope.tenant(), u)).toList(), notice);
        }
    }

    /** The metric a change is for, as it would be with the change's expression for a composite. */
    private Metric candidateMetric(SemanticModel m, CaliberChange c) {
        Metric existing = m.metric(c.metric()).orElse(null);
        String expression = c.definition().expression();
        if (existing != null) {
            if (expression != null && existing.type() == MetricType.COMPOSITE) {
                return new Metric(
                        existing.key(),
                        existing.name(),
                        existing.synonyms(),
                        existing.description(),
                        existing.domain(),
                        existing.type(),
                        existing.unit(),
                        existing.format(),
                        existing.polarity(),
                        existing.defaultCaliber(),
                        existing.owner(),
                        MetricExpression.metrics(expression),
                        existing.offline());
            }
            return existing;
        }
        return store.composite(c.metric())
                .map(d -> d.toMetric(c.caliberId(), expression))
                .orElseThrow(
                        () -> new BiException(ErrorCode.NOT_FOUND, "指标 " + c.metric() + " 不存在"));
    }

    private Metric visibleMetric(SemanticModel m, String key, Scope scope) {
        return m.metric(key)
                .filter(x -> SemanticSearch.visible(m, x.domain(), scope))
                .orElseThrow(
                        () -> new BiException(ErrorCode.NOT_FOUND, "指标 " + key + " 不存在或你没有权限查看"));
    }

    private @Nullable CaliberChange openChange(String key) {
        return store.changes(key).stream().filter(CaliberChange::open).findFirst().orElse(null);
    }

    /** A stored version; one proposed in another tenant is reported as missing. */
    private CaliberChange change(Scope scope, String key, int version) {
        return store.change(key + "@v" + version)
                .filter(c -> MetricQueries.known(c, semantics.current(scope), scope))
                .orElseThrow(() ->
                        new BiException(
                                ErrorCode.NOT_FOUND, "版本 " + key + "@v" + version + " 不存在"));
    }

    private CaliberChange mine(Scope scope, String key, int version, Status expected) {
        Access.requireSteward(scope);
        CaliberChange c = change(scope, key, version);
        semantics.requireEditable(Owned.METRIC, key, scope);
        if (!c.proposedBy().equals(scope.userId())) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED, "只有提交人 " + c.proposedBy() + " 可以这样做");
        }
        if (c.status() != expected) {
            throw new BiException(ErrorCode.CONFLICT, c.caliberId() + " 已" + label(c.status()));
        }
        return c;
    }

    private CaliberChange reviewable(Scope scope, String key, int version) {
        Access.requireSteward(scope);
        CaliberChange c = change(scope, key, version);
        semantics.requireEditable(Owned.METRIC, key, scope);
        if (c.status() != Status.REVIEW) {
            throw new BiException(
                    ErrorCode.CONFLICT, c.caliberId() + " 不在评审中（" + label(c.status()) + "）");
        }
        if (c.proposedBy().equals(scope.userId())) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "不能评审自己提交的口径，请让其他数据管理员或平台管理员评审");
        }
        return c;
    }

    private void save(CaliberChange next, CaliberChange previous) {
        if (!store.update(next, previous.updatedAt())) {
            throw new BiException(ErrorCode.CONFLICT, next.caliberId() + " 刚被别人改过，请刷新后重试");
        }
    }

    private static MetricCaliber proposed(CaliberChange c) {
        return c.definition()
                .toCaliber(
                        c.metric(),
                        c.version(),
                        c.dataset(),
                        c.reason(),
                        CaliberStatus.DRAFT,
                        null);
    }

    private static boolean same(MetricCaliber a, MetricCaliber b) {
        return a.contentSignature().equals(b.contentSignature());
    }

    private int nextVersion(SemanticModel m, String key) {
        int inModel =
                m.unfiltered().calibersOf(key).stream()
                        .mapToInt(MetricCaliber::version)
                        .max()
                        .orElse(0);
        int stored = store.changes(key).stream().mapToInt(CaliberChange::version).max().orElse(0);
        return Math.max(inModel, stored) + 1;
    }

    /** Now, to the millisecond, so stored times compare equal when read back. */
    private java.time.Instant now() {
        return clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }

    private static @Nullable String blank(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String label(Status s) {
        return switch (s) {
            case DRAFT -> "是草稿";
            case REVIEW -> "在评审中";
            case ACTIVE -> "生效";
            case RETIRED -> "停用";
        };
    }
}

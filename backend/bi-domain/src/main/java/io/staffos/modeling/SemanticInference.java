package io.staffos.modeling;

import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceType;
import io.staffos.modeling.DatabasePlanner.Candidate;
import io.staffos.modeling.DatabasePlanner.Catalog;
import io.staffos.modeling.DatabasePlanner.Proposal;
import io.staffos.modeling.SemanticProtocol.Claim;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** 只对整库分析产生的公开候选术语做有限推断，模型始终没有执行权限。 */
public final class SemanticInference {
    static final int MAX_SUBJECTS = 60;
    static final int MAX_ALIASES = 5;
    private static final int BATCH = 12;

    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }

    @FunctionalInterface
    public interface Model {
        String complete(Scope scope, String system, String user);
    }

    public record Stats(
            Mode mode,
            int subjects,
            int calls,
            int proposed,
            int verified,
            int accepted,
            boolean failed) {}

    private final Mode mode;
    private final java.util.function.Function<Scope, Model> provider;
    private final Consumer<Stats> observer;

    public SemanticInference(Mode mode, Model model) {
        this(mode, model, ignored -> {});
    }

    public SemanticInference(Mode mode, Model model, Consumer<Stats> observer) {
        this(mode, ignored -> model, observer);
    }

    public SemanticInference(
            Mode mode,
            java.util.function.Function<Scope, Model> provider,
            Consumer<Stats> observer) {
        this.mode = Objects.requireNonNull(mode);
        this.provider = Objects.requireNonNull(provider);
        this.observer = Objects.requireNonNull(observer);
    }

    public static SemanticInference off() {
        return new SemanticInference(Mode.OFF, (scope, system, user) -> "[]");
    }

    private record Identity(SemanticSubject.Origin source, String label) {}

    private static Identity identity(SemanticSubject s) {
        return new Identity(s.origin(), s.label());
    }

    List<Proposal> analyze(Catalog catalog, List<Proposal> plans, Runnable checkpoint) {
        if (mode == Mode.OFF
                || catalog.truncated()
                || catalog.source().type() == DataSourceType.FILE) {
            return plans;
        }
        var fields = new LinkedHashMap<Identity, List<SemanticSubject>>();
        for (var p : plans) {
            if ("READY".equals(p.candidate().status())) {
                for (var s : SemanticSubject.collect(catalog, p.draft())) {
                    fields.computeIfAbsent(identity(s), ignored -> new ArrayList<>()).add(s);
                }
            }
        }
        var subjects = fields.values().stream().map(List::getFirst).limit(MAX_SUBJECTS).toList();
        var run = new Run(catalog.scope(), checkpoint);
        var proposed = new ArrayList<Claim>();
        var verified = new ArrayList<Claim>();
        for (int i = 0; i < subjects.size(); i += BATCH) {
            var slice = subjects.subList(i, Math.min(i + BATCH, subjects.size()));
            if (!run.check(slice, proposed, verified)) {
                report(
                        new Stats(
                                mode,
                                subjects.size(),
                                run.calls,
                                proposed.size(),
                                verified.size(),
                                0,
                                true));
                return plans;
            }
        }
        var index = new InferredTerms(catalog, plans, proposed);
        var bindings = new LinkedHashMap<String, List<Claim>>();
        for (var claim : index.unique(verified)) {
            for (var s : fields.get(identity(claim.subject()))) {
                bindings.computeIfAbsent(s.dataset(), ignored -> new ArrayList<>())
                        .add(new Claim(s, claim.alias()));
            }
        }
        return enrich(
                catalog,
                plans,
                bindings,
                new Stats(
                        mode,
                        subjects.size(),
                        run.calls,
                        proposed.size(),
                        verified.size(),
                        0,
                        false));
    }

    private List<Proposal> enrich(
            Catalog catalog,
            List<Proposal> plans,
            Map<String, List<Claim>> bindings,
            Stats counts) {
        int accepted = 0;
        var results = new ArrayList<Proposal>();
        for (var plan : plans) {
            var terms = bindings.getOrDefault(plan.draft().key(), List.of());
            var enriched = InferredTerms.bind(catalog, plan, terms);
            accepted += enriched.candidate().terms().size() - plan.candidate().terms().size();
            results.add(enriched);
        }
        report(
                new Stats(
                        mode,
                        counts.subjects(),
                        counts.calls(),
                        counts.proposed(),
                        counts.verified(),
                        accepted,
                        false));
        return mode == Mode.ACTIVE ? results : plans;
    }

    private void report(Stats stats) {
        try {
            observer.accept(stats);
        } catch (RuntimeException ignored) {
            // 统计不可用时不影响已核验的草稿。
        }
    }

    Proposal reviewed(Catalog catalog, Proposal base, Candidate selected) {
        return mode == Mode.ACTIVE ? InferredTerms.restore(catalog, base, selected) : base;
    }

    private final class Run {
        private final Scope scope;
        private final Runnable checkpoint;
        private int calls;
        private Model model;

        private Run(Scope scope, Runnable checkpoint) {
            this.scope = scope;
            this.checkpoint = checkpoint;
        }

        private boolean check(
                List<SemanticSubject> slice, List<Claim> proposed, List<Claim> verified) {
            checkpoint.run();
            final List<Claim> batch;
            try {
                if (model == null) {
                    model = provider.apply(scope);
                }
                calls++;
                batch =
                        SemanticProtocol.proposals(
                                model.complete(
                                        scope,
                                        SemanticProtocol.GENERATE,
                                        SemanticProtocol.request(slice)),
                                slice);
            } catch (RuntimeException failure) {
                return failed();
            }
            checkpoint.run();
            proposed.addAll(batch);
            if (batch.isEmpty()) {
                return true;
            }
            var palette = slice.reversed();
            try {
                calls++;
                var reply =
                        model.complete(
                                scope,
                                SemanticProtocol.VERIFY,
                                SemanticProtocol.review(palette, batch));
                verified.addAll(SemanticProtocol.verified(reply, palette, batch));
            } catch (RuntimeException failure) {
                return failed();
            }
            checkpoint.run();
            return true;
        }

        private boolean failed() {
            checkpoint.run();
            if (Thread.currentThread().isInterrupted()) {
                throw new java.util.concurrent.CancellationException("建模推断中断");
            }
            return false;
        }
    }
}

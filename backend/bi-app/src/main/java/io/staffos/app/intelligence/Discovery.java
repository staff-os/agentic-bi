package io.staffos.app.intelligence;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.nlq.HintResolver;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.app.config.HintSettings;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Hint;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class Discovery {
    private final SemanticRepository models;
    private final VectorIndex vectors;
    private final GraphIndex graphIndex;
    private final @Nullable Hints hints;
    private final @Nullable HintStore published;
    private final @Nullable HintRuntime runtime;
    private final List<Hint> configured;
    private @Nullable GraphAssist assist;

    private record Hints(
            HintSettings.Mode mode,
            HintResolver resolver,
            MeterRegistry meters,
            @Nullable SemanticHintIndex index) {
        ParseOutcome.Clarify apply(
                ParseOutcome.Clarify baseline,
                String q,
                SemanticModel model,
                Scope scope,
                boolean remote,
                CatalogGraph graph,
                boolean observe) {
            try {
                var decision = resolver.resolve(baseline, q, model, scope);
                if (remote
                        && index != null
                        && decision.status() != HintResolver.Status.COMPOSED
                        && decision.status() != HintResolver.Status.AMBIGUOUS) {
                    // 仅向量阶段失败时保留原有的组合判断，不能重新放出已经被排除的候选。
                    try {
                        var recall = index.recall(scope.tenant(), graph.namespace());
                        if (recall != null) {
                            decision = resolver.vectorFallback(decision, q, model, scope, recall);
                        }
                    } catch (io.staffos.agent.nlq.ModelCallTrace.Blocked denied) {
                        if (!denied.allowRules()) {
                            throw denied;
                        }
                        io.staffos.common.OperationContext.outcome(
                                io.staffos.common.OperationContext.Outcome.MODEL_FALLBACK);
                    } catch (RuntimeException ex) {
                        meters.counter("bi.hints.vector.failures", "mode", mode.name()).increment();
                    }
                }
                meters.counter(
                                "bi.hints.decisions",
                                "mode",
                                mode.name(),
                                "status",
                                decision.status().name(),
                                "changed",
                                Boolean.toString(
                                        !baseline.options().equals(decision.reply().options())))
                        .increment();
                var shown = mode == HintSettings.Mode.ACTIVE ? decision.reply() : baseline;
                return observe
                        ? shown.observed(
                                new ParseOutcome.Recall(
                                        mode.name(),
                                        decision.status(),
                                        !baseline.options().equals(decision.reply().options())))
                        : shown;
            } catch (io.staffos.agent.nlq.ModelCallTrace.Blocked denied) {
                throw denied;
            } catch (RuntimeException ex) {
                meters.counter("bi.hints.failures", "mode", mode.name()).increment();
                return baseline;
            }
        }
    }

    public Discovery(SemanticRepository models, VectorIndex vectors, GraphIndex graphIndex) {
        this(models, vectors, graphIndex, null, null, List.of(), null);
    }

    public Discovery(
            SemanticRepository models,
            VectorIndex vectors,
            GraphIndex graphIndex,
            HintSettings settings,
            QueryService queries,
            MeterRegistry meters) {
        this(models, vectors, graphIndex, settings, queries, meters, null);
    }

    public Discovery(
            SemanticRepository models,
            VectorIndex vectors,
            GraphIndex graphIndex,
            HintSettings settings,
            QueryService queries,
            MeterRegistry meters,
            @Nullable SemanticHintIndex index) {
        this(models, vectors, graphIndex, settings, queries, meters, index, null);
    }

    public Discovery(
            SemanticRepository models,
            VectorIndex vectors,
            GraphIndex graphIndex,
            HintSettings settings,
            QueryService queries,
            MeterRegistry meters,
            @Nullable SemanticHintIndex index,
            @Nullable HintStore published) {
        this(models, vectors, graphIndex, settings, queries, meters, index, published, null);
    }

    @Autowired
    public Discovery(
            SemanticRepository models,
            VectorIndex vectors,
            GraphIndex graphIndex,
            HintSettings settings,
            QueryService queries,
            MeterRegistry meters,
            @Nullable SemanticHintIndex index,
            @Nullable HintStore published,
            @Nullable HintRuntime runtime) {
        this(
                models,
                vectors,
                graphIndex,
                new Hints(
                        settings.mode(),
                        new HintResolver(settings.entries(), queries),
                        meters,
                        index),
                published,
                settings.entries(),
                runtime);
    }

    private Discovery(
            SemanticRepository models,
            VectorIndex vectors,
            GraphIndex graphIndex,
            @Nullable Hints hints,
            @Nullable HintStore published,
            List<Hint> configured,
            @Nullable HintRuntime runtime) {
        this.runtime = runtime;
        this.published = published;
        this.configured = configured;
        this.hints = hints;
        this.models = models;
        this.vectors = vectors;
        this.graphIndex = graphIndex;
    }

    /** 图谱辅助可以缺省，未设置时候选与原来一致。 */
    @Autowired(required = false)
    public void setGraphAssist(GraphAssist graphAssist) {
        this.assist = graphAssist;
    }

    public record MetricMatch(
            String key, String name, String description, String reason, double score) {}

    public record Matches(List<MetricMatch> items, String engine, boolean degraded) {}

    public record Neighborhood(
            String root,
            List<CatalogGraph.Node> nodes,
            List<CatalogGraph.Edge> edges,
            String engine,
            boolean degraded) {}

    public Matches search(Scope scope, String text) {
        if (text == null || text.isBlank() || text.length() > 300) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请输入 1–300 字的检索词");
        }
        return rank(new CatalogGraph(models.current(scope), scope), text, true, scope.tenant());
    }

    /** 使用本轮已限定的数据目录。以指标为中心时，补充同源和有依赖关系的指标，避免仅共享大区就推荐无关业务。 */
    public List<String> recommend(SemanticModel model, Scope scope, String text, boolean remote) {
        var graph = new CatalogGraph(model, scope);
        var matches = rank(graph, text, remote, scope.tenant());
        var keys = new java.util.LinkedHashSet<String>();
        // 稠密向量可能对整个小目录都有正相似度。明确点名时先保留命中项，再沿同源和依赖边扩展。
        var named =
                new SemanticSearch()
                        .mentions(model, text, scope).stream()
                                .filter(hit -> hit.kind() == SemanticSearch.Kind.METRIC)
                                .map(SemanticSearch.Hit::key)
                                .filter(key -> graph.nodes().containsKey("metric:" + key))
                                .collect(java.util.stream.Collectors.toSet());
        matches.items().stream()
                .map(MetricMatch::key)
                .filter(key -> named.isEmpty() || named.contains(key))
                .limit(named.isEmpty() ? 3 : 6)
                .forEach(keys::add);
        if (!keys.isEmpty()) {
            String root = "metric:" + keys.iterator().next();
            for (var edge : graphIndex.links(graph, root, 2).edges()) {
                if (!edge.relation().equals("取自") && !edge.relation().equals("依赖")) {
                    continue;
                }
                for (String id : List.of(edge.source(), edge.target())) {
                    if (id.startsWith("metric:") && graph.nodes().containsKey(id)) {
                        keys.add(graph.nodes().get(id).key());
                    }
                }
            }
        }
        return keys.stream().limit(6).toList();
    }

    private Matches rank(CatalogGraph graph, String text, boolean allowRemote, String tenant) {
        return rank(graph, text, allowRemote, tenant, false);
    }

    private Matches rank(
            CatalogGraph graph, String text, boolean allowRemote, String tenant, boolean replay) {
        String q = text.toLowerCase(Locale.ROOT).strip();
        if (TermVectors.clean(q).isBlank()) {
            return new Matches(List.of(), "local", false);
        }
        var scores =
                replay
                        ? vectors.preview(graph, text)
                        : vectors.scores(graph, text, allowRemote, tenant);
        // 维度或数据集命中时，优先召回与之相连的指标，而不是只检索指标自身文本。
        var root =
                graph.nodes().values().stream()
                        .filter(n -> !"metric".equals(n.type()))
                        .filter(n ->
                                q.equalsIgnoreCase(n.key())
                                        || q.contains(n.name().toLowerCase(Locale.ROOT)))
                        .max(Comparator.comparingInt(n -> n.name().length()));
        var links =
                root.map(n ->
                                replay
                                        ? new GraphIndex.Links(
                                                graph.neighborhood(n.id(), 1), "local", false)
                                        : graphIndex.links(graph, n.id(), 1))
                        .orElse(new GraphIndex.Links(List.of(), "", false));
        var related = new HashSet<String>();
        links.edges().forEach(e -> related.add(e.source()));
        String stemMatch = vectors.uniqueLabel(graph, text);
        List<MetricMatch> matches = new ArrayList<>();
        for (var doc : graph.documents()) {
            double score = scores.values().getOrDefault(doc.key(), 0.0);
            var terms =
                    Stream.concat(Stream.of(doc.name(), doc.key()), doc.aliases().stream())
                            .map(s -> s.toLowerCase(Locale.ROOT))
                            .toList();
            String reason = "向量相似";
            if (terms.contains(q)) {
                score += 3;
                reason = "精确匹配";
            } else if (terms.stream()
                    .anyMatch(s -> s.contains(q) || (!s.isBlank() && q.contains(s)))) {
                score += 2;
                reason = "名称或同义词";
            } else if (!stemMatch.isEmpty() && doc.key().equals(stemMatch)) {
                score += 1.5;
                reason = "名称或同义词";
            } else if (related.contains("metric:" + doc.key())) {
                score += 1;
                reason = "图谱关联";
            } else if (doc.context().toLowerCase(Locale.ROOT).contains(q)) {
                score += 0.65;
                reason = "关联数据集或维度";
            } else if (doc.description() != null
                    && doc.description().toLowerCase(Locale.ROOT).contains(q)) {
                score += 0.8;
                reason = "指标定义";
            }
            if (score >= 0.14 && Double.isFinite(score)) {
                matches.add(
                        new MetricMatch(doc.key(), doc.name(), doc.description(), reason, score));
            }
        }
        matches.sort(
                Comparator.comparingDouble(MetricMatch::score)
                        .reversed()
                        .thenComparing(MetricMatch::key));
        String engine = scores.engine() + (links.engine().isEmpty() ? "" : " / " + links.engine());
        return new Matches(
                matches.stream().limit(20).toList(), engine, scores.degraded() || links.degraded());
    }

    /** 缺少指标时提供候选，不自动替换用户已明确选择的口径。 */
    public ParseOutcome suggest(
            ParseOutcome result, String q, SemanticModel model, Scope scope, boolean allowRemote) {
        return suggest(result, q, model, scope, allowRemote, true);
    }

    public ParseOutcome suggest(
            ParseOutcome result,
            String q,
            SemanticModel model,
            Scope scope,
            boolean allowRemote,
            boolean freshQuestion) {
        if (!(result instanceof ParseOutcome.Clarify c) || !"append".equals(c.kind())) {
            return result;
        }
        var graph = new CatalogGraph(model, scope);
        var matches = rank(graph, q, allowRemote, scope.tenant());
        var baseline = options(c, matches);
        if (!freshQuestion || c.modelMayAnswer()) {
            return baseline;
        }
        // 先用图谱去掉不支持已知条件的指标。业务词义能确定目标时，仍以它的结论为准。
        if (assist != null) {
            baseline = assist.apply(baseline, q, model, scope, graph);
        }
        if (hints == null) {
            return baseline;
        }
        try {
            var mode = runtime == null ? hints.mode() : runtime.current(scope.tenant()).mode();
            if (mode == HintSettings.Mode.OFF) {
                return baseline;
            }
            var entries = published == null ? List.<Hint>of() : published.current(scope.tenant());
            if (entries.isEmpty()
                    && configured.stream().noneMatch(h -> h.tenant().equals(scope.tenant()))) {
                return baseline;
            }
            var resolver =
                    entries.isEmpty() ? hints.resolver() : hints.resolver().withAdditional(entries);
            return new Hints(mode, resolver, hints.meters(), hints.index())
                    .apply(
                            baseline,
                            q,
                            model,
                            scope,
                            allowRemote && !matches.degraded(),
                            graph,
                            runtime != null);
        } catch (io.staffos.agent.nlq.ModelCallTrace.Blocked denied) {
            throw denied;
        } catch (RuntimeException ex) {
            hints.meters().counter("bi.hints.read.failures").increment();
            return baseline;
        }
    }

    /** 回放仅使用内存目录和本地词向量，不写外部索引，不调用模型。 */
    ParseOutcome replay(
            ParseOutcome parsed,
            String text,
            SemanticModel model,
            Scope scope,
            HintResolver resolver) {
        if (!(parsed instanceof ParseOutcome.Clarify c)
                || !"append".equals(c.kind())
                || c.modelMayAnswer()) {
            return parsed;
        }
        var matches = rank(new CatalogGraph(model, scope), text, false, scope.tenant(), true);
        return resolver.resolve(options(c, matches), text, model, scope).reply();
    }

    private static ParseOutcome.Clarify options(ParseOutcome.Clarify c, Matches matches) {
        var options =
                matches.items().stream()
                        .limit(4)
                        .map(x -> new ParseOutcome.Clarify.Option(x.name(), x.name()))
                        .toList();
        return options.isEmpty()
                ? c
                : new ParseOutcome.Clarify(c.question(), c.kind(), c.text(), options);
    }

    public Neighborhood neighborhood(Scope scope, String key, int depth) {
        if (depth < 1 || depth > 2) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "关系深度应为 1 或 2");
        }
        var g = new CatalogGraph(models.current(scope), scope);
        String root = "metric:" + key;
        if (!g.nodes().containsKey(root)) {
            throw new BiException(ErrorCode.NOT_FOUND, "指标不存在或不可见");
        }
        var links = graphIndex.links(g, root, depth);
        Set<String> ids = new HashSet<>(Set.of(root));
        var edges =
                links.edges().stream()
                        .sorted(
                                Comparator.comparing((CatalogGraph.Edge e) ->
                                                !e.source().equals(root)
                                                        && !e.target().equals(root))
                                        .thenComparing(CatalogGraph.Edge::target))
                        .limit(200)
                        .toList();
        edges.forEach(edge -> {
            ids.add(edge.source());
            ids.add(edge.target());
        });
        return new Neighborhood(
                root,
                g.nodes().values().stream().filter(n -> ids.contains(n.id())).toList(),
                edges,
                links.engine(),
                links.degraded());
    }
}

package io.staffos.app.intelligence;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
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
import org.springframework.stereotype.Service;

@Service
public class Discovery {
  private final SemanticRepository models;
  private final VectorIndex vectors;
  private final GraphIndex graphIndex;

  public Discovery(SemanticRepository models, VectorIndex vectors, GraphIndex graphIndex) {
    this.models = models;
    this.vectors = vectors;
    this.graphIndex = graphIndex;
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
    return rank(new CatalogGraph(models.current(), scope), text, true, scope.tenant());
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
    String q = text.toLowerCase(Locale.ROOT).strip();
    if (TermVectors.clean(q).isBlank()) {
      return new Matches(List.of(), "local", false);
    }
    var scores = vectors.scores(graph, text, allowRemote, tenant);
    // 维度或数据集命中时，优先召回与之相连的指标，而不是只检索指标自身文本。
    var root =
        graph.nodes().values().stream()
            .filter(n -> !"metric".equals(n.type()))
            .filter(
                n -> q.equalsIgnoreCase(n.key()) || q.contains(n.name().toLowerCase(Locale.ROOT)))
            .max(Comparator.comparingInt(n -> n.name().length()));
    var links =
        root.map(n -> graphIndex.links(graph, n.id(), 1))
            .orElse(new GraphIndex.Links(List.of(), "", false));
    var related = new HashSet<String>();
    links.edges().forEach(e -> related.add(e.source()));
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
      } else if (terms.stream().anyMatch(s -> s.contains(q) || (!s.isBlank() && q.contains(s)))) {
        score += 2;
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
        matches.add(new MetricMatch(doc.key(), doc.name(), doc.description(), reason, score));
      }
    }
    matches.sort(
        Comparator.comparingDouble(MetricMatch::score).reversed().thenComparing(MetricMatch::key));
    String engine = scores.engine() + (links.engine().isEmpty() ? "" : " / " + links.engine());
    return new Matches(
        matches.stream().limit(20).toList(), engine, scores.degraded() || links.degraded());
  }

  /** 缺少指标时提供候选，不自动替换用户已明确选择的口径。 */
  public ParseOutcome suggest(
      ParseOutcome result, String q, SemanticModel model, Scope scope, boolean allowRemote) {
    if (!(result instanceof ParseOutcome.Clarify c) || !"append".equals(c.kind())) {
      return result;
    }
    var matches = rank(new CatalogGraph(model, scope), q, allowRemote, scope.tenant());
    var options =
        matches.items().stream()
            .limit(4)
            .map(x -> new ParseOutcome.Clarify.Option(x.name(), x.name()))
            .toList();
    return options.isEmpty()
        ? result
        : new ParseOutcome.Clarify(c.question(), c.kind(), c.text(), options);
  }

  public Neighborhood neighborhood(Scope scope, String key, int depth) {
    if (depth < 1 || depth > 2) {
      throw new BiException(ErrorCode.INVALID_REQUEST, "关系深度应为 1 或 2");
    }
    var g = new CatalogGraph(models.current(), scope);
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
                        !e.source().equals(root) && !e.target().equals(root))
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

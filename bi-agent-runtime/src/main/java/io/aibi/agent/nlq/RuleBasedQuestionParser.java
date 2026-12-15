package io.aibi.agent.nlq;

import io.aibi.common.Scope;
import io.aibi.query.protocol.QueryParser;
import io.aibi.semantic.model.Dimension;
import io.aibi.semantic.model.Enums.VerifiedQueryStatus;
import io.aibi.semantic.model.SemanticModel;
import io.aibi.semantic.model.VerifiedQuery;
import io.aibi.semantic.service.SemanticModelLoader;
import io.aibi.semantic.service.SemanticSearch;
import io.aibi.semantic.service.SemanticSearch.Hit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic parser for common questions, used as the fast path and as the fallback when no
 * model is configured. Order: verified queries (exact question) → semantic mentions → time, trend,
 * comparison and ranking phrases. A question with no metric, or with a word that names several
 * metrics, comes back as a clarification.
 */
public final class RuleBasedQuestionParser implements QuestionParser {
  private static final Pattern TOP =
      Pattern.compile("(?:前|top|TOP|Top)\\s*([0-9]+|[一二两三四五六七八九十]+)");
  private static final Pattern BOTTOM = Pattern.compile("(?:后|倒数)\\s*([0-9]+|[一二两三四五六七八九十]+)");
  private static final Pattern GROUP_HINT = Pattern.compile("(按|分|各|每个|每一个|不同)");

  private final SemanticSearch search = new SemanticSearch();
  private final QueryParser queryParser = new QueryParser();

  @Override
  public ParseOutcome parse(String question, SemanticModel model, Scope scope) {
    String hash = SemanticModelLoader.questionHash(question);
    for (VerifiedQuery vq : model.verifiedQueries()) {
      if (vq.status() == VerifiedQueryStatus.ACTIVE && vq.questionHash().equals(hash)) {
        QuestionFrame frame =
            new QuestionFrame(
                vq.metrics(),
                vq.dimensions(),
                Map.of(),
                null,
                null,
                null,
                null,
                null,
                false,
                List.of("命中已验证查询「" + vq.question() + "」"));
        return new ParseOutcome.Understood(
            queryParser.parse(vq.query()), frame, "verified:" + vq.id());
      }
    }
    return frame(question, model, scope);
  }

  /** Recognizes the parts of a question without the verified-query shortcut. */
  public ParseOutcome frame(String question, SemanticModel model, Scope scope) {
    List<Hit> hits = search.mentions(model, question, scope);
    List<String> understood = new ArrayList<>();
    Map<String, Set<String>> metricsByText = new LinkedHashMap<>();
    Set<String> metrics = new LinkedHashSet<>();
    Map<String, List<String>> filters = new LinkedHashMap<>();
    Set<String> dims = new LinkedHashSet<>();
    for (Hit h : hits) {
      switch (h.kind()) {
        case METRIC -> {
          metrics.add(h.key());
          metricsByText.computeIfAbsent(h.matchedText(), k -> new LinkedHashSet<>()).add(h.key());
        }
        case DIMENSION_VALUE -> {
          List<String> values = filters.computeIfAbsent(h.key(), k -> new ArrayList<>());
          if (!values.contains(h.value())) {
            values.add(h.value());
          }
        }
        default -> dims.add(h.key());
      }
    }
    for (Map.Entry<String, Set<String>> e : metricsByText.entrySet()) {
      if (e.getValue().size() > 1) {
        return clarifyAmbiguous(question, e.getKey(), e.getValue(), model);
      }
    }
    if (metrics.isEmpty()) {
      return clarifyMetric(question, model, scope);
    }
    // A dimension that only appears as the parent of a filtered value is a filter, not a group.
    boolean groupHint = GROUP_HINT.matcher(question).find();
    dims.removeIf(d -> filters.containsKey(d) && !groupHint);
    metrics.forEach(m -> understood.add("指标：" + model.metric(m).map(x -> x.name()).orElse(m)));
    filters.forEach((d, v) -> understood.add(dimName(model, d) + "：" + String.join("、", v)));
    dims.forEach(d -> understood.add("按" + dimName(model, d) + "拆分"));
    String q = question.toLowerCase(Locale.ROOT);
    TimePhrases.Range range = TimePhrases.range(question);
    if (range != null) {
      understood.add("时间：" + range.label());
    }
    String grain = TimePhrases.grain(question, range);
    if (grain != null) {
      understood.add("趋势粒度：" + grain);
    }
    String compare = TimePhrases.compare(question, range);
    if (compare != null) {
      understood.add("对比：" + compare);
    }
    Integer top = null;
    boolean asc = false;
    Matcher t = TOP.matcher(q);
    Matcher b = BOTTOM.matcher(q);
    if (t.find()) {
      top = TimePhrases.number(t.group(1));
    } else if (b.find()) {
      top = TimePhrases.number(b.group(1));
      asc = true;
    } else if (!dims.isEmpty() && q.matches(".*(最高|最多|最大|排名|排行).*")) {
      top = 10;
    } else if (!dims.isEmpty() && q.matches(".*(最低|最少|最小).*")) {
      top = 10;
      asc = true;
    }
    if (top != null) {
      understood.add((asc ? "后 " : "前 ") + top + " 名");
    }
    QuestionFrame frame =
        new QuestionFrame(
            List.copyOf(metrics),
            List.copyOf(dims),
            filters,
            range == null ? null : range.relative(),
            range == null ? null : range.n(),
            grain,
            compare,
            top,
            asc,
            understood);
    return new ParseOutcome.Understood(frame.toQuery(), frame, "rule");
  }

  private static String dimName(SemanticModel model, String key) {
    return model.dimension(key).map(Dimension::name).orElse(key);
  }

  private static ParseOutcome clarifyAmbiguous(
      String question, String text, Set<String> keys, SemanticModel model) {
    List<String> options = new ArrayList<>();
    for (String k : keys) {
      String name = model.metric(k).map(m -> m.name()).orElse(k);
      options.add(question.replace(text, name));
    }
    return new ParseOutcome.Clarify("「" + text + "」可能指多个指标，你想看哪一个？", options);
  }

  private ParseOutcome clarifyMetric(String question, SemanticModel model, Scope scope) {
    List<String> options =
        model.metrics().stream()
            .filter(m -> SemanticSearch.visible(model, m.domain(), scope))
            .limit(4)
            .map(m -> question.strip() + "的" + m.name())
            .toList();
    return new ParseOutcome.Clarify("没有识别到要看的指标，你想看哪个指标？", options);
  }
}

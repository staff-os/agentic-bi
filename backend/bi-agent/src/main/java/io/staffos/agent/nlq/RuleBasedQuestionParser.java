package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.protocol.QueryParser;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.SemanticModelLoader;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic parser for common questions, used as the fast path and as the fallback when no
 * model is configured. Order: verified queries (exact question) → semantic mentions → time, trend,
 * comparison and ranking phrases. A question with no metric, or with a word that names several
 * metrics, comes back as a clarification.
 *
 * <p>With the previous answer's frame as context, a follow-up ("那华南呢", "换成订单数", "按渠道拆开", "去掉大区筛选")
 * is merged into that frame: what the message names replaces the same kind of condition, everything
 * else is kept.
 */
public final class RuleBasedQuestionParser implements QuestionParser {
  private static final Pattern TOP =
      Pattern.compile("(?:前|top|TOP|Top)\\s*([0-9]+|[一二两三四五六七八九十]+)(?![0-9天日周年]|个?月|个?星期)");
  private static final Pattern BOTTOM = Pattern.compile("(?:后|倒数)\\s*([0-9]+|[一二两三四五六七八九十]+)");
  private static final Pattern GROUP_HINT = Pattern.compile("(按|分|各|每个|每一个|不同)");
  private static final Pattern FOLLOW_UP =
      Pattern.compile(
          "^\\s*(那|那么|换成|改成|改为|再|只看|去掉|去除|取消|不按|不看|不分|不对比|不排名|不限|全部|也|同时)" + "|呢[\\s？?。!！]*$");
  private static final Pattern ADD_DIMS = Pattern.compile("(再|同时|也)按");
  private static final Pattern ADD_METRICS = Pattern.compile("(也|同时)再?(看|加)|再加");
  private static final Pattern NO_COMPARE = Pattern.compile("不(要)?(对比|比较|看环比|看同比)|取消对比");
  private static final Pattern NO_TOP = Pattern.compile("不(要)?排名|取消排名|全部显示");
  private static final String DROP_FILTER = "(去掉|去除|取消|不限|全部|所有)";
  private static final String DROP_DIM = "(不按|不看|不分|不拆)";
  private final SemanticSearch search = new SemanticSearch();
  private final QueryParser queryParser = new QueryParser();

  /** What one message mentions, before it is combined with any context. */
  private record Mentions(
      List<Hit> hits,
      List<String> asked,
      List<String> metrics,
      Map<String, List<String>> filters,
      List<String> dims,
      Set<String> dropFilters,
      Set<String> dropDims,
      boolean groupHint,
      TimePhrases.@Nullable Range range,
      @Nullable Integer top,
      boolean ascending,
      boolean noCompare,
      boolean noTop,
      boolean trendOrCompare) {

    boolean saysAnything() {
      return !metrics.isEmpty()
          || !filters.isEmpty()
          || !dims.isEmpty()
          || !dropFilters.isEmpty()
          || !dropDims.isEmpty()
          || range != null
          || top != null
          || noCompare
          || noTop
          || trendOrCompare;
    }
  }

  @Override
  public ParseOutcome parse(String question, SemanticModel model, Scope scope) {
    return parse(question, model, scope, Turn.NEW);
  }

  @Override
  public ParseOutcome parse(String question, SemanticModel model, Scope scope, Turn turn) {
    var context = turn.previous();
    if (context != null && turn.choice() == null && context.metrics().size() == 2) {
      var previous = context.metrics();
      for (String ref : List.of("前者", "后者", "前一个指标", "后一个指标")) {
        if (question.contains(ref)) {
          String key = ref.startsWith("前") ? previous.getFirst() : previous.getLast();
          var metric = model.metric(key).filter(m -> SemanticSearch.queryable(model, m, scope));
          if (metric.isPresent()) {
            question = "那" + question.replace(ref, metric.get().name());
          }
          break;
        }
      }
    }
    Object recognized = recognize(question, model, scope, turn);
    if (recognized instanceof ParseOutcome.Clarify c) {
      return c;
    }
    Mentions m = (Mentions) recognized;
    QuestionFrame previous = turn.previous();
    if (previous != null && isFollowUp(question, m)) {
      ParseOutcome.Clarify unsupported = unsupported(question, m, model, scope);
      return unsupported != null ? unsupported : followUp(question, m, previous, model);
    }
    if (turn.choice() == null) {
      ParseOutcome verified = verified(question, model, scope);
      if (verified != null) {
        return verified;
      }
    }
    // 已验证问句由管理员核对过，规则表达不了的条件也以它为准，因此放在后面检查。
    ParseOutcome.Clarify unsupported = unsupported(question, m, model, scope);
    return unsupported != null ? unsupported : newQuestion(question, m, model, scope);
  }

  private static ParseOutcome.@Nullable Clarify unsupported(
      String question, Mentions m, SemanticModel model, Scope scope) {
    return m.asked().isEmpty()
        ? null
        : Unsupported.find(question, m.hits(), m.asked(), model, scope);
  }

  /** Recognizes the parts of a question without the verified-query shortcut or any context. */
  public ParseOutcome frame(String question, SemanticModel model, Scope scope) {
    Object recognized = recognize(question, model, scope, Turn.NEW);
    if (recognized instanceof ParseOutcome.Clarify c) {
      return c;
    }
    Mentions m = (Mentions) recognized;
    ParseOutcome.Clarify unsupported = unsupported(question, m, model, scope);
    return unsupported != null ? unsupported : newQuestion(question, m, model, scope);
  }

  /** Whether the words alone mark a follow-up; such a message never reaches a verified query. */
  public static boolean wordedAsFollowUp(String question) {
    return FOLLOW_UP.matcher(question).find();
  }

  /** A follow-up starts or ends like one, or names conditions but no metric. */
  static boolean isFollowUp(String question, boolean namesMetric, boolean saysAnything) {
    if (wordedAsFollowUp(question)) {
      return true;
    }
    return !namesMetric && saysAnything;
  }

  private static boolean isFollowUp(String question, Mentions m) {
    return isFollowUp(question, !m.metrics().isEmpty(), m.saysAnything());
  }

  private @Nullable ParseOutcome verified(String question, SemanticModel model, Scope scope) {
    String hash = SemanticModelLoader.questionHash(question);
    for (VerifiedQuery vq : model.verifiedQueries(scope.tenant())) {
      if (vq.status() == VerifiedQueryStatus.ACTIVE && vq.questionHash().equals(hash)) {
        var query = queryParser.parse(vq.query());
        QuestionFrame frame =
            QuestionFrame.fromQuery(query, List.of("命中已验证查询「" + vq.question() + "」"));
        return new ParseOutcome.Understood(query, frame, "verified:" + vq.id());
      }
    }
    return null;
  }

  // ------------------------------------------------------------------ recognition

  /** The mentions of a message, or a clarification when a word means several things. */
  private Object recognize(String question, SemanticModel model, Scope scope, Turn turn) {
    List<Hit> hits = search.mentions(model, question, scope);
    Map<String, Set<String>> metricsByText = new LinkedHashMap<>();
    for (Hit h : hits) {
      if (h.kind() == SemanticSearch.Kind.METRIC) {
        metricsByText.computeIfAbsent(h.matchedText(), k -> new LinkedHashSet<>()).add(h.key());
      }
    }
    for (Map.Entry<String, Set<String>> e : metricsByText.entrySet()) {
      if (e.getValue().size() > 1) {
        return clarifyMetric(e.getKey(), e.getValue(), model);
      }
    }
    var resolved = DimensionResolver.resolve(hits, model, scope, turn);
    if (resolved.clarification() != null) {
      return resolved.clarification();
    }
    hits = resolved.hits();
    List<String> asked =
        hits.stream().filter(h -> h.kind() == SemanticSearch.Kind.METRIC).map(Hit::key).toList();
    QuestionFrame context = turn.previous();
    if (asked.isEmpty() && context != null) {
      asked = context.metrics();
    }
    Set<String> metrics = new LinkedHashSet<>();
    Map<String, List<String>> filters = new LinkedHashMap<>();
    Set<String> dims = new LinkedHashSet<>();
    Set<String> dropFilters = new LinkedHashSet<>();
    Set<String> dropDims = new LinkedHashSet<>();
    for (Hit h : hits) {
      String quoted = Pattern.quote(h.matchedText());
      switch (h.kind()) {
        case METRIC -> metrics.add(h.key());
        case DIMENSION_VALUE -> {
          if (Pattern.compile("(去掉|去除)" + quoted).matcher(question).find()) {
            dropFilters.add(h.key());
            continue;
          }
          List<String> values = filters.computeIfAbsent(h.key(), k -> new ArrayList<>());
          if (!values.contains(h.value())) {
            values.add(h.value());
          }
        }
        default -> {
          if (Pattern.compile(DROP_DIM + quoted).matcher(question).find()) {
            dropDims.add(h.key());
          } else if (Pattern.compile(DROP_FILTER + quoted + "|" + quoted + "不限")
              .matcher(question)
              .find()) {
            dropFilters.add(h.key());
          } else {
            dims.add(h.key());
          }
        }
      }
    }
    // A dimension that only appears as the parent of a filtered value is a filter, not a group.
    boolean groupHint = GROUP_HINT.matcher(question).find();
    dims.removeIf(d -> filters.containsKey(d) && !groupHint);
    String q = question.toLowerCase(Locale.ROOT);
    Integer top = null;
    boolean asc = false;
    Matcher t = TOP.matcher(q);
    Matcher b = BOTTOM.matcher(q);
    if (t.find()) {
      top = TimePhrases.number(t.group(1));
    } else if (b.find()) {
      top = TimePhrases.number(b.group(1));
      asc = true;
    }
    return new Mentions(
        hits,
        asked,
        List.copyOf(metrics),
        filters,
        List.copyOf(dims),
        dropFilters,
        dropDims,
        groupHint,
        TimePhrases.range(question),
        top,
        asc,
        NO_COMPARE.matcher(question).find(),
        NO_TOP.matcher(question).find(),
        TimePhrases.grain(question, null) != null || TimePhrases.compare(question, null) != null);
  }

  // ------------------------------------------------------------------ new questions

  private ParseOutcome newQuestion(String question, Mentions m, SemanticModel model, Scope scope) {
    if (m.metrics().isEmpty()) {
      return clarifyNoMetric(question, model, scope);
    }
    TimePhrases.Range range = m.range();
    Integer top = m.top();
    boolean asc = m.ascending();
    String q = question.toLowerCase(Locale.ROOT);
    if (top == null && !m.dims().isEmpty() && q.matches(".*(最高|最多|最大|排名|排行).*")) {
      top = 10;
    } else if (top == null && !m.dims().isEmpty() && q.matches(".*(最低|最少|最小).*")) {
      top = 10;
      asc = true;
    }
    QuestionFrame frame =
        new QuestionFrame(
            m.metrics(),
            m.dims(),
            m.filters(),
            range == null ? null : range.relative(),
            range == null ? null : range.n(),
            TimePhrases.grain(question, range),
            m.noCompare() ? null : TimePhrases.compare(question, range),
            top,
            asc,
            List.of());
    frame = frame.withUnderstood(FrameText.understood(frame, model));
    return new ParseOutcome.Understood(frame.toQuery(), frame, "rule");
  }

  // ------------------------------------------------------------------ follow-ups

  private static ParseOutcome followUp(
      String question, Mentions m, QuestionFrame prev, SemanticModel model) {
    List<String> metrics = m.metrics().isEmpty() ? prev.metrics() : m.metrics();
    if (!m.metrics().isEmpty() && ADD_METRICS.matcher(question).find()) {
      Set<String> both = new LinkedHashSet<>(prev.metrics());
      both.addAll(m.metrics());
      metrics = List.copyOf(both);
    }
    Map<String, List<String>> filters = new LinkedHashMap<>(prev.filters());
    Set<String> dims = new LinkedHashSet<>(prev.dimensions());
    m.filters()
        .forEach((d, values) -> {
          filters.put(d, values);
          if (!m.groupHint()) {
            dims.remove(d);
          }
        });
    if (!m.dims().isEmpty()) {
      if (!ADD_DIMS.matcher(question).find()) {
        dims.clear();
      }
      dims.addAll(m.dims());
    }
    m.dropFilters().forEach(filters::remove);
    m.dropDims().forEach(dims::remove);
    String prevRange = prev.range();
    TimePhrases.Range range =
        m.range() != null
            ? m.range()
            : prevRange == null ? null : new TimePhrases.Range(prevRange, prev.n(), prevRange);
    String grain = TimePhrases.grain(question, range);
    String compare = m.noCompare() ? null : TimePhrases.compare(question, range);
    Integer top = m.top();
    boolean asc = m.ascending();
    if (top == null && !m.noTop()) {
      top = prev.top();
      asc = prev.ascending();
    }
    QuestionFrame frame =
        new QuestionFrame(
            metrics,
            List.copyOf(dims),
            filters,
            range == null ? null : range.relative(),
            range == null ? null : range.n(),
            grain != null ? grain : prev.grain(),
            compare != null || m.noCompare() ? compare : prev.compare(),
            top,
            top != null && asc,
            List.of());
    frame = frame.withUnderstood(FrameText.understood(frame, model));
    return new ParseOutcome.Understood(
        frame.toQuery(), frame, "rule", difference(prev, frame, model));
  }

  /** What the follow-up kept, brought and took away, as condition labels. */
  static ParseOutcome.FollowUp difference(
      QuestionFrame prev, QuestionFrame next, SemanticModel model) {
    List<String> before =
        FrameText.conditions(prev, model).stream().map(FrameText.Condition::label).toList();
    List<String> after =
        FrameText.conditions(next, model).stream().map(FrameText.Condition::label).toList();
    return new ParseOutcome.FollowUp(
        after.stream().filter(before::contains).toList(),
        after.stream().filter(x -> !before.contains(x)).toList(),
        before.stream().filter(x -> !after.contains(x)).toList());
  }

  // ------------------------------------------------------------------ clarifications

  private static ParseOutcome.Clarify clarifyMetric(
      String text, Set<String> keys, SemanticModel model) {
    List<ParseOutcome.Clarify.Option> options = new ArrayList<>();
    for (String k : keys) {
      String name = FrameText.metricName(model, k);
      options.add(new ParseOutcome.Clarify.Option(name, name));
    }
    return new ParseOutcome.Clarify("「" + text + "」可能指多个指标，你想看哪一个？", "replace", text, options);
  }

  private static ParseOutcome.Clarify clarifyNoMetric(
      String question, SemanticModel model, Scope scope) {
    List<ParseOutcome.Clarify.Option> options =
        model.metrics().stream()
            .filter(m -> SemanticSearch.queryable(model, m, scope))
            .limit(4)
            .map(m -> new ParseOutcome.Clarify.Option(m.name(), m.name()))
            .toList();
    if (options.isEmpty()) {
      throw new io.staffos.common.BiException(
          io.staffos.common.ErrorCode.INVALID_QUERY, "当前范围暂无可用指标，请切换数据集，或联系数据管理员配置指标");
    }
    return new ParseOutcome.Clarify("没有识别到要看的指标，你想看哪个指标？", "append", question.strip(), options);
  }
}

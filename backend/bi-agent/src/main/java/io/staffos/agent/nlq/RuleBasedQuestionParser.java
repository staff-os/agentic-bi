package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.protocol.QueryParser;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.SemanticModelLoader;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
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
      Pattern.compile(
          "(?:前|top|TOP|Top)\\s*([0-9]+|[一二两三四五六七八九十]+)(?![0-9一二两三四五六七八九十天日周年%％]|个?月|个?星期)");
  private static final Pattern BOTTOM =
      Pattern.compile("(?:后|倒数)\\s*([0-9]+|[一二两三四五六七八九十]+)(?![0-9.%％])");
  private static final Pattern MOST =
      Pattern.compile("最([高多大好低少小差])的?\\s*(?:([0-9]+|[一二两三四五六七八九十]+)\\s*[个名家])?");
  private static final Pattern FIRST = Pattern.compile("(?:排名?|排行)?第一名?(?![个次周季月天步])");
  private static final Pattern SIDE_BY_SIDE = Pattern.compile("对比|比较|相比|分别|各自|比");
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
  private static final Pattern NO_LIMIT = Pattern.compile("去掉数值条件|不限(?:数值|大小)");
  private static final Pattern MORE_LIMITS = Pattern.compile("(再|也|同时|并且)");
  private static final Pattern TAKE_AWAY = Pattern.compile("去掉|去除|不看|不要");
  private final Supplier<LocalDate> today;
  private final SemanticSearch search = new SemanticSearch();
  private final QueryParser queryParser = new QueryParser();

  /**
   * @param today the day relative and calendar periods are counted from
   */
  public RuleBasedQuestionParser(Supplier<LocalDate> today) {
    this.today = today;
  }

  /** What one message mentions, before it is combined with any context. */
  private record Mentions(
      Unsupported.Asked said,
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
      boolean noLimit,
      boolean trendOrCompare) {

    boolean saysAnything() {
      return !metrics.isEmpty()
          || !filters.isEmpty()
          || !dims.isEmpty()
          || !dropFilters.isEmpty()
          || !dropDims.isEmpty()
          || !said.conditions().excluded().isEmpty()
          || said.conditions().limit() != null
          || said.calc().calc() != null
          || said.calc().none()
          || noLimit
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
      ParseOutcome.Clarify unsupported = unsupported(m, previous, model, scope);
      return unsupported != null ? unsupported : followUp(question, m, previous, model, scope);
    }
    if (turn.choice() == null) {
      ParseOutcome verified = verified(question, model, scope);
      if (verified != null) {
        return verified;
      }
    }
    // 已验证问句由管理员核对过，规则表达不了的条件也以它为准，因此放在后面检查。
    ParseOutcome.Clarify unsupported = unsupported(m, null, model, scope);
    return unsupported != null ? unsupported : newQuestion(question, m, model, scope);
  }

  private static ParseOutcome.@Nullable Clarify unsupported(
      Mentions m, @Nullable QuestionFrame previous, SemanticModel model, Scope scope) {
    // 新话题未提及指标时，不能拿上一轮的指标判断计量要求。
    if ((previous == null && m.metrics().isEmpty()) || m.said().metrics().isEmpty()) {
      return null;
    }
    return Unsupported.find(asked(m, previous), model, scope);
  }

  /** The message with what the answer would take over from the previous one. */
  private static Unsupported.Asked asked(Mentions m, @Nullable QuestionFrame previous) {
    Unsupported.Asked a = m.said();
    if (previous == null) {
      return a;
    }
    return new Unsupported.Asked(
        a.question(),
        a.plain(),
        a.unread(),
        a.hits(),
        a.metrics(),
        a.conditions(),
        a.range() != null ? a.range() : TimePhrases.Range.of(previous),
        a.compare() != null ? a.compare() : previous.compare(),
        a.calc(),
        a.lists() || !previous.dimensions().isEmpty() || previous.grain() != null,
        true,
        a.today());
  }

  /** 只取去掉已识别时间、维度和过滤条件后唯一且连续的中文业务片段。 */
  @Nullable String vectorSpan(
      String question, SemanticModel model, Scope scope, boolean conversion) {
    if (!(recognize(question, model, scope, Turn.NEW) instanceof Mentions m)
        || !m.metrics().isEmpty()
        || m.top() != null
        || m.said().compare() != null
        || m.said().calc().calc() != null
            && !(conversion && QuestionFrame.SHARE.equals(m.said().calc().calc()))
        || !m.said().conditions().excluded().isEmpty()
        || m.said().conditions().limit() != null) {
      return null;
    }
    String unread = m.said().unread();
    if (conversion && question.endsWith("比例") && unread.endsWith("  ")) {
      unread = unread.substring(0, unread.length() - 2) + "比例";
    }
    Matcher matcher = VECTOR_WORDS.matcher(unread);
    if (!matcher.find()) {
      return null;
    }
    String span = matcher.group();
    if (matcher.find()
        || span.length() > 32
        || !question.contains(span)
        || question.indexOf(span) != question.lastIndexOf(span)) {
      return null;
    }
    return canReplaceHint(question, span, model, scope, conversion) ? span : null;
  }

  private static final Pattern VECTOR_WORDS = Pattern.compile("[\\p{IsHan}]{3,}");

  /** 业务词仅可替换尚未识别的片段，不能覆盖时间、维度或筛选，也不能丢掉词后的限制。 */
  boolean canReplaceHint(
      String question, String span, SemanticModel model, Scope scope, boolean conversion) {
    if (!(recognize(question, model, scope, Turn.NEW) instanceof Mentions m)
        || !m.metrics().isEmpty()) {
      return false;
    }
    int start = question.indexOf(span);
    String unread = m.said().unread();
    // 访客与付款动作都明确时，比例属于转化指标本身。只允许恢复计算解析器遮掉的比率词。
    String expected = conversion ? Calculations.read(span, span).rest() : span;
    if (start < 0
        || !unread.regionMatches(true, start, expected, 0, span.length())
        || conversion && m.said().hits().stream().anyMatch(h -> span.contains(h.matchedText()))) {
      return false;
    }
    StringBuilder rest = new StringBuilder(unread);
    Conditions.blank(rest, start, start + span.length());
    return Leftover.words(rest.toString()).isEmpty();
  }

  /** Whether a model's query takes in everything the question says that the rules recognized. */
  boolean stated(String question, SemanticModel model, Scope scope, QuestionFrame actual) {
    if (!(recognize(question, model, scope, Turn.NEW) instanceof Mentions m)) {
      return false;
    }
    Integer top = m.top();
    return (m.metrics().isEmpty() || m.metrics().equals(actual.metrics()))
        && actual.dimensions().equals(m.dims())
        && actual.filters().equals(m.filters())
        && actual.thresholds().equals(m.said().conditions().thresholds())
        && java.util.Objects.equals(TimePhrases.grain(m.said().plain(), m.range()), actual.grain())
        && (top == null || top.equals(actual.top()) && m.ascending() == actual.ascending())
        && Unsupported.stated(m.said(), actual, model, scope);
  }

  /** Recognizes the parts of a question without the verified-query shortcut or any context. */
  public ParseOutcome frame(String question, SemanticModel model, Scope scope) {
    Object recognized = recognize(question, model, scope, Turn.NEW);
    if (recognized instanceof ParseOutcome.Clarify c) {
      return c;
    }
    Mentions m = (Mentions) recognized;
    ParseOutcome.Clarify unsupported = unsupported(m, null, model, scope);
    return unsupported != null ? unsupported : newQuestion(question, m, model, scope);
  }

  /** What an analysis plan cannot take over from a question, or null. */
  public static ParseOutcome.@Nullable Clarify beyondPlans(
      String question, QuestionFrame frame, LocalDate today) {
    return Unsupported.inPlan(question, frame, today);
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
    Ratio ratio = m.said().calc().ratio();
    return ratio != null && ratio.goesOn()
        || isFollowUp(question, !m.metrics().isEmpty(), m.saysAnything());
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

  /** Asks which metric is meant when one word names several. */
  private static ParseOutcome.@Nullable Clarify severalMetrics(
      List<Hit> hits, SemanticModel model) {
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
    return null;
  }

  /** The mentions of a message, or a clarification when a word means several things. */
  private Object recognize(String question, SemanticModel model, Scope scope, Turn turn) {
    List<Hit> found = search.mentions(model, question, scope);
    ParseOutcome.Clarify several = severalMetrics(found, model);
    if (several != null) {
      return several;
    }
    found = MetricRequirements.resolveAmounts(question, found, model, scope, search);
    var resolved = DimensionResolver.resolve(found, model, scope, turn);
    if (resolved.clarification() != null) {
      return resolved.clarification();
    }
    LocalDate day = today.get();
    QuestionFrame context = turn.previous();
    Named named = named(question, resolved.hits(), context, day, model, scope);
    List<Hit> hits = named.hits();
    Calculations.Said calc = named.calc();
    Ratio ratio = calc.ratio();
    List<String> asked = named.asked(context);
    String plain = calc.rest();
    String timeless = TimePhrases.without(plain, day);
    Conditions conditions =
        Conditions.read(
            question,
            timeless,
            hits,
            asked,
            calc.after(context == null ? null : context.calc()),
            ratio,
            model,
            scope);
    String rest = conditions.rest().toLowerCase(Locale.ROOT);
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
          if (!rest.contains(h.matchedText().toLowerCase(Locale.ROOT))) {
            continue;
          }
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
          if (!rest.contains(h.matchedText().toLowerCase(Locale.ROOT))) {
            continue;
          }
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
    // 「华东和华南对比」要分开看，不能加在一起。
    if (SIDE_BY_SIDE.matcher(rest).find() && TimePhrases.compare(plain, null, day) == null) {
      filters.forEach((d, values) -> {
        if (values.size() > 1) {
          dims.add(d);
        }
      });
    }
    // 「前三季度」是时间，不是排名。
    Ranking ranking = ranking(timeless.toLowerCase(Locale.ROOT));
    if (ratio != null) {
      calc = calc.dividing(ratio.ranked(ranking.at(), question, hits));
    }
    TimePhrases.Range range = TimePhrases.range(plain, day);
    boolean trend = TimePhrases.grain(plain, null) != null;
    return new Mentions(
        new Unsupported.Asked(
            question,
            plain,
            unranked(without(conditions.rest(), found, null)),
            hits,
            asked,
            conditions,
            range,
            TimePhrases.compare(plain, range, day),
            calc,
            !dims.isEmpty() || trend,
            false,
            day),
        ratio != null
            ? ratio.metrics()
            : rankedFirst(metrics, hits, question.toLowerCase(Locale.ROOT), ranking.at()),
        filters,
        List.copyOf(dims),
        dropFilters,
        dropDims,
        groupHint,
        range,
        ranking.top(),
        ranking.ascending(),
        NO_COMPARE.matcher(question).find(),
        NO_TOP.matcher(question).find(),
        NO_LIMIT.matcher(question).find(),
        trend || TimePhrases.compare(plain, null, day) != null);
  }

  /** The names in a question, and what it calculates from the metrics among them. */
  private record Named(List<Hit> hits, Calculations.Said calc) {
    /** The metrics it is about: those it names, else those of the previous answer. */
    List<String> asked(@Nullable QuestionFrame context) {
      Ratio ratio = calc.ratio();
      if (ratio != null) {
        return ratio.metrics();
      }
      List<String> own =
          hits.stream().filter(h -> h.kind() == SemanticSearch.Kind.METRIC).map(Hit::key).toList();
      return own.isEmpty() && context != null ? context.metrics() : own;
    }
  }

  private static Named named(
      String question,
      List<Hit> hits,
      @Nullable QuestionFrame context,
      LocalDate day,
      SemanticModel model,
      Scope scope) {
    String plain = without(question, hits, SemanticSearch.Kind.METRIC);
    Ratio ratio = Ratio.find(question, plain, hits, context, day);
    if (ratio != null) {
      // 已发布的同公式指标口径经过确认，优先于临时计算。
      List<Hit> published = ratio.published(question, hits, model, scope);
      if (published != null) {
        return named(question, published, context, day, model, scope);
      }
      Calculations.Said said = calculation(ratio.rest(), day);
      if (said.calc() == null && !said.none()) {
        return new Named(hits, said.dividing(ratio));
      }
    }
    return new Named(hits, calculation(plain, day));
  }

  /** 「平均每天」「占比」不是趋势，也不是对比，先认出来再看时间。 */
  private static Calculations.Said calculation(String plain, LocalDate day) {
    String said = TimePhrases.compared(plain, day);
    return Calculations.read(said, TimePhrases.without(said, day));
  }

  /**
   * The ranking asked for.
   *
   * @param at where its words start; -1 when there are none
   */
  private record Ranking(@Nullable Integer top, boolean ascending, int at) {}

  private static Ranking ranking(String q) {
    Matcher t = TOP.matcher(q);
    if (t.find()) {
      return new Ranking(TimePhrases.number(t.group(1)), false, t.start());
    }
    Matcher b = BOTTOM.matcher(q);
    if (b.find()) {
      return new Ranking(TimePhrases.number(b.group(1)), true, b.start());
    }
    Matcher most = MOST.matcher(q);
    if (most.find()) {
      return most.group(2) == null
          ? new Ranking(null, false, most.start())
          : new Ranking(
              TimePhrases.number(most.group(2)), "低少小差".contains(most.group(1)), most.start());
    }
    Matcher first = FIRST.matcher(q);
    return first.find() ? new Ranking(1, false, first.start()) : new Ranking(null, false, -1);
  }

  /** The metric named just before a ranking first, as results are ordered by the first one. */
  private static List<String> rankedFirst(Set<String> metrics, List<Hit> hits, String q, int at) {
    if (at < 0) {
      return List.copyOf(metrics);
    }
    List<String> out = new ArrayList<>(metrics);
    hits.stream()
        .filter(h -> h.kind() == SemanticSearch.Kind.METRIC)
        .filter(h -> q.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT), at) >= 0)
        .max(
            java.util.Comparator.comparingInt(
                h -> q.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT), at)))
        .ifPresent(h -> {
          out.remove(h.key());
          out.addFirst(h.key());
        });
    return List.copyOf(out);
  }

  /** The text with 前三名 and the like replaced by spaces. */
  private static String unranked(String text) {
    String s = text;
    for (Pattern p : List.of(TOP, BOTTOM, MOST, FIRST)) {
      s = p.matcher(s).replaceAll(m -> " ".repeat(m.group().length()));
    }
    return s;
  }

  /** The text with the names of a kind, or of every kind, replaced by spaces. */
  private static String without(String text, List<Hit> hits, SemanticSearch.@Nullable Kind kind) {
    String s = text.toLowerCase(Locale.ROOT);
    StringBuilder out = new StringBuilder(text);
    for (Hit h : hits) {
      String word = h.matchedText().toLowerCase(Locale.ROOT);
      for (int i = kind == null || h.kind() == kind ? s.indexOf(word) : -1;
          i >= 0;
          i = s.indexOf(word, i + word.length())) {
        Conditions.blank(out, i, i + word.length());
      }
    }
    return out.toString();
  }

  // ------------------------------------------------------------------ new questions

  private ParseOutcome newQuestion(String question, Mentions m, SemanticModel model, Scope scope) {
    if (m.metrics().isEmpty()) {
      return clarifyNoMetric(question, model, scope);
    }
    Unsupported.Asked said = m.said();
    TimePhrases.Range range = m.range();
    Integer top = m.top();
    boolean asc = m.ascending();
    // 「排名前10%」已经当作条件，不再另外排名。
    String q = said.conditions().rest().toLowerCase(Locale.ROOT);
    if (top == null && !m.dims().isEmpty() && q.matches(".*(最高|最多|最大|最好|排名|排行).*")) {
      top = 10;
    } else if (top == null && !m.dims().isEmpty() && q.matches(".*(最低|最少|最小|最差).*")) {
      top = 10;
      asc = true;
    }
    QuestionFrame frame =
        new QuestionFrame(
            m.metrics(),
            m.dims(),
            m.filters(),
            said.conditions().excluded(),
            said.lists() ? said.conditions().thresholds() : List.of(),
            range == null ? null : range.dates(),
            range == null ? null : range.relative(),
            range == null ? null : range.n(),
            TimePhrases.grain(said.plain(), range),
            m.noCompare() ? null : said.compare(),
            said.calc().calc(),
            top,
            asc,
            List.of());
    ParseOutcome.Clarify wrong = Calculations.check(question, frame, said.calc(), model, scope);
    if (wrong != null) {
      return wrong;
    }
    frame = frame.withUnderstood(FrameText.understood(frame, model));
    return new ParseOutcome.Understood(frame.toQuery(), frame, "rule");
  }

  // ------------------------------------------------------------------ follow-ups

  private static ParseOutcome followUp(
      String question, Mentions m, QuestionFrame prev, SemanticModel model, Scope scope) {
    List<String> metrics = metrics(question, m, prev);
    Unsupported.Asked said = m.said();
    Map<String, List<String>> filters = new LinkedHashMap<>(prev.filters());
    Map<String, List<String>> excluded = new LinkedHashMap<>(prev.excluded());
    Set<String> dims = new LinkedHashSet<>(prev.dimensions());
    said.conditions()
        .excluded()
        .forEach((d, values) -> exclude(question, d, values, filters, excluded));
    m.filters()
        .forEach((d, values) -> {
          filters.put(d, values);
          excluded.remove(d);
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
    m.dropFilters().forEach(excluded::remove);
    m.dropDims().forEach(dims::remove);
    TimePhrases.Range range = m.range() != null ? m.range() : TimePhrases.Range.of(prev);
    String grain = TimePhrases.grain(said.plain(), range);
    if (grain == null) {
      grain = prev.grain();
    }
    String compare = comparison(m, prev, range);
    String calc = said.calc().calc();
    if (QuestionFrame.DAILY.equals(calc)) {
      // 日均不能再按时间拆分，以刚说的为准。
      grain = TimePhrases.grain(said.plain(), range);
    }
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
            excluded,
            dims.isEmpty() && grain == null ? List.of() : limits(question, m, prev, metrics),
            range == null ? null : range.dates(),
            range == null ? null : range.relative(),
            range == null ? null : range.n(),
            grain,
            compare,
            calculation(m, prev),
            top,
            top != null && asc,
            List.of());
    ParseOutcome.Clarify wrong = Calculations.check(question, frame, said.calc(), model, scope);
    if (wrong != null && calc == null && !QuestionFrame.RATIO.equals(frame.calc())) {
      // 沿用的占比或日均在新条件下没有意义，回到指标本身。
      frame = frame.calculated(null);
      wrong = Calculations.check(question, frame, said.calc(), model, scope);
    }
    if (wrong != null) {
      return wrong;
    }
    frame = frame.withUnderstood(FrameText.understood(frame, model));
    return new ParseOutcome.Understood(
        frame.toQuery(), frame, "rule", difference(prev, frame, model));
  }

  /** The metrics of a follow-up: the ones it names, added to the earlier ones when it says so. */
  private static List<String> metrics(String question, Mentions m, QuestionFrame prev) {
    if (m.metrics().isEmpty()) {
      return prev.metrics();
    }
    if (!ADD_METRICS.matcher(question).find()) {
      return m.metrics();
    }
    Set<String> both = new LinkedHashSet<>(prev.metrics());
    both.addAll(m.metrics());
    return List.copyOf(both);
  }

  /** The calculation of a follow-up. 换了指标后，原来的比例不再适用。 */
  private static @Nullable String calculation(Mentions m, QuestionFrame prev) {
    Calculations.Said said = m.said().calc();
    String kept = said.after(prev.calc());
    return said.calc() == null && QuestionFrame.RATIO.equals(kept) && !m.metrics().isEmpty()
        ? null
        : kept;
  }

  private static @Nullable String comparison(
      Mentions m, QuestionFrame prev, TimePhrases.@Nullable Range range) {
    String calc = m.said().calc().calc();
    if (QuestionFrame.DAILY.equals(calc) || QuestionFrame.RATIO.equals(calc)) {
      // 日均和比例不能对比，以刚说的为准。
      return m.said().compare();
    }
    if (m.noCompare()) {
      return null;
    }
    LocalDate day = m.said().today();
    String said = TimePhrases.compare(m.said().plain(), range, day);
    if (said != null || prev.compare() == null) {
      return said;
    }
    // 换了时间后，环比的上一期也跟着换。没有上一期可比时不再对比。
    return m.range() == null || "yoy".equals(prev.compare())
        ? prev.compare()
        : TimePhrases.previous(range, day);
  }

  /** 去掉华东 first undoes a filter on 华东; anything else leaves the values out. */
  private static void exclude(
      String question,
      String dimension,
      List<String> values,
      Map<String, List<String>> filters,
      Map<String, List<String>> excluded) {
    List<String> chosen = filters.getOrDefault(dimension, List.of());
    List<String> left = chosen.stream().filter(v -> !values.contains(v)).toList();
    filters.remove(dimension);
    if (!left.isEmpty()) {
      filters.put(dimension, left);
      return;
    }
    if (!chosen.isEmpty() && TAKE_AWAY.matcher(question).find()) {
      return;
    }
    Set<String> all = new LinkedHashSet<>();
    if (MORE_LIMITS.matcher(question).find()) {
      all.addAll(excluded.getOrDefault(dimension, List.of()));
    }
    all.addAll(values);
    excluded.put(dimension, List.copyOf(all));
  }

  private static List<Threshold> limits(
      String question, Mentions m, QuestionFrame prev, List<String> metrics) {
    List<Threshold> said = m.said().conditions().thresholds();
    List<Threshold> out = new ArrayList<>();
    if (!m.noLimit() && (said.isEmpty() || MORE_LIMITS.matcher(question).find())) {
      out.addAll(prev.thresholds());
    }
    out.addAll(said);
    return out.stream().filter(t -> t.on(metrics)).distinct().toList();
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

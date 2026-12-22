package io.staffos.agent.nlq;

import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Exclusions (除了华东) and metric limits (超过100万) in a question.
 *
 * @param excluded dimension key to the values left out
 * @param thresholds limits on metrics
 * @param unclear a limit that is there but cannot be told, e.g. 100万左右 or 环比超过10%
 * @param limit the first limit's words; null when there is none
 * @param rest the question with these conditions blanked out, as long as the question
 */
record Conditions(
    Map<String, List<String>> excluded,
    List<Threshold> thresholds,
    @Nullable String unclear,
    @Nullable String limit,
    String rest) {

  private static final String EXCLUDE =
      "(?:除了?|除去|除开|不含|不包括|不包含|不算|(?<!要)不要|(?<!看)不看|(?<!是)不是|(?<!有)没有|排除掉?|剔除掉?|扣除|去掉|去除|非)";
  private static final String AND = "\\s*[、和与及跟]?\\s*";

  private static final String AMOUNT =
      "([0-9零一二两三四五六七八九十百千万亿][0-9.,零一二两三四五六七八九十百千万亿]*+(?:[wWkK](?![A-Za-z]))?+)\\s*+(%?+)";
  private static final String UNIT = "(?:[元块单件笔]|个(?!月|星期|季度|百分点))?+";

  /** Days, ranks and counts of things are not amounts of a metric. */
  private static final String NOT_TIME = "(?!\\s*(?:[天日周月年号名位季]|个(?:月|星期|季度)))";

  private static final Map<String, String> OPS = new LinkedHashMap<>();

  static {
    for (String w : "没有超过 没超过 没有过 没过 未超过 不超过 不高于 不大于 不多于 至多 <= ≤".split(" ")) {
      OPS.put(w, "lte");
    }
    for (String w : "不低于 不少于 不小于 至少 达到 >= ≥".split(" ")) {
      OPS.put(w, "gte");
    }
    for (String w : "没有达到 没达到 未达到 没到 不到 不足 低于 小于 少于 < ＜".split(" ")) {
      OPS.put(w, "lt");
    }
    for (String w : "超过 超出 大于 高于 多于 突破 超 过 破 > ＞".split(" ")) {
      OPS.put(w, "gt");
    }
  }

  private static final Pattern BETWEEN =
      Pattern.compile(
          "(?:(?:介于|在)|(?=[0-9零一二两三四五六七八九十百千万亿.,%wWkK元块单件笔个到至和~～—\\s-]{3,30}之间))"
              + AMOUNT
              + UNIT
              + "\\s*[到至和~～—-]\\s*"
              + AMOUNT
              + UNIT
              + NOT_TIME
              + "(?:之间)?");
  private static final Pattern BEFORE =
      Pattern.compile(
          "("
              + OPS.keySet().stream()
                  .sorted(Comparator.comparingInt(String::length).reversed())
                  .map(w -> w.equals("过") ? "(?<![通经去度])过" : Pattern.quote(w))
                  .collect(Collectors.joining("|"))
              + ")了?\\s*"
              + AMOUNT
              + UNIT
              + NOT_TIME);
  private static final Pattern AFTER =
      Pattern.compile("在?" + AMOUNT + UNIT + "(及?以上|及?以下|以内|左右|上下)");
  private static final Pattern CHANGE = Pattern.compile("环比|同比|增|涨|跌|降|幅|占比|比例");

  /**
   * @param timeless the question with its time phrases blanked out
   * @param metrics the metrics asked for, or the previous answer's for a follow-up
   */
  static Conditions read(
      String question, String timeless, List<Hit> hits, List<String> metrics, SemanticModel model) {
    StringBuilder rest = new StringBuilder(timeless);
    Map<String, List<String>> excluded = exclusions(hits, rest);
    List<Threshold> limits = new ArrayList<>();
    String unclear = null;
    String first = null;
    int at = question.length();
    for (Pattern p : List.of(BETWEEN, BEFORE, AFTER)) {
      Matcher m = p.matcher(rest.toString());
      while (m.find()) {
        String metric = metricBefore(question, m.start(), hits, metrics);
        List<Threshold> read = metric == null ? List.of() : limits(p, m, metric, question, model);
        if (read.isEmpty() && unclear == null) {
          unclear = m.group().strip();
        }
        limits.addAll(read);
        if (m.start() < at) {
          at = m.start();
          first = m.group().strip();
        }
        blank(rest, m.start(), m.end());
      }
    }
    return new Conditions(excluded, List.copyOf(limits), unclear, first, rest.toString());
  }

  // ------------------------------------------------------------------ exclusions

  private static Map<String, List<String>> exclusions(List<Hit> hits, StringBuilder rest) {
    List<Hit> values = hits.stream().filter(h -> h.kind() == Kind.DIMENSION_VALUE).toList();
    if (values.isEmpty()) {
      return Map.of();
    }
    String one = words(values.stream().map(Hit::matchedText));
    Stream<String> names =
        hits.stream().filter(h -> h.kind() == Kind.DIMENSION).map(Hit::matchedText);
    String item = one + words(Stream.concat(names, values.stream().map(Hit::name))) + "?";
    String list = "(" + item + "(?:" + AND + item + ")*)(?!\\s*(?:筛选|条件|限制))";
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (String form :
        List.of(EXCLUDE + "\\s*" + list + "(?:以外|之外|外)?", list + "\\s*(?:以外|之外|除外|不算|不计|剔除)")) {
      Matcher m = Pattern.compile(form, Pattern.CASE_INSENSITIVE).matcher(rest.toString());
      while (m.find()) {
        String span = m.group(1).toLowerCase(Locale.ROOT);
        for (Hit h : values) {
          if (span.contains(h.matchedText().toLowerCase(Locale.ROOT))) {
            List<String> of = out.computeIfAbsent(h.key(), k -> new ArrayList<>());
            if (!of.contains(h.value())) {
              of.add(h.value());
            }
          }
        }
        blank(rest, m.start(), m.end());
      }
    }
    return out;
  }

  private static String words(Stream<String> texts) {
    return texts
        .distinct()
        .sorted(Comparator.comparingInt(String::length).reversed())
        .map(Pattern::quote)
        .collect(Collectors.joining("|", "(?:", ")"));
  }

  // ------------------------------------------------------------------ limits

  private static List<Threshold> limits(
      Pattern p, Matcher m, String metric, String question, SemanticModel model) {
    int named = lastEnd(question, m.start(), metric, model);
    // 「环比超过10%」限制的是变化幅度，不是指标本身。
    if (CHANGE.matcher(question.substring(named, m.start())).find()) {
      return List.of();
    }
    boolean percent = model.metric(metric).filter(x -> "percent".equals(x.format())).isPresent();
    if (p == BETWEEN) {
      BigDecimal high = amount(m.group(3), m.group(4), percent);
      // 「50到100万之间」两头都是万。
      String unit = m.group(1).matches("[0-9.]+") ? m.group(3).replaceAll("^[0-9.,]+", "") : "";
      BigDecimal low =
          amount(m.group(1) + unit, m.group(2).isEmpty() ? m.group(4) : m.group(2), percent);
      return low == null || high == null || low.compareTo(high) > 0
          ? List.of()
          : List.of(new Threshold(metric, "gte", low), new Threshold(metric, "lte", high));
    }
    int number = p == BEFORE ? 2 : 1;
    String word = p == BEFORE ? m.group(1) : m.group(3);
    String op =
        p == BEFORE
            ? OPS.get(word)
            : word.endsWith("以上")
                ? "gte"
                : word.equals("以内") ? "lte" : word.endsWith("以下") ? "lt" : null;
    BigDecimal value = amount(m.group(number), m.group(number + 1), percent);
    return op == null || value == null ? List.of() : List.of(new Threshold(metric, op, value));
  }

  /** The amount in the metric's own unit; null when it does not fit the metric. */
  private static @Nullable BigDecimal amount(String digits, String sign, boolean percent) {
    BigDecimal v = Amounts.read(digits);
    if (v == null) {
      return null;
    }
    if (!sign.isEmpty()) {
      return percent ? v.movePointLeft(2) : null;
    }
    // 「转化率高于5」说不清是 5% 还是 500%。
    return percent && v.compareTo(BigDecimal.ONE) > 0 ? null : v;
  }

  /** The metric a limit is about: the one named just before it, or else the only one. */
  private static @Nullable String metricBefore(
      String question, int at, List<Hit> hits, List<String> metrics) {
    String s = question.toLowerCase(Locale.ROOT);
    return hits.stream()
        .filter(h -> h.kind() == Kind.METRIC)
        .filter(h -> s.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT), at) >= 0)
        .max(
            Comparator.comparingInt(
                h -> s.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT), at)))
        .map(Hit::key)
        .orElse(metrics.size() == 1 ? metrics.getFirst() : null);
  }

  private static int lastEnd(String question, int at, String metric, SemanticModel model) {
    String s = question.substring(0, at).toLowerCase(Locale.ROOT);
    return model
        .metric(metric)
        .map(x -> Stream.concat(Stream.of(x.name()), x.synonyms().stream()))
        .orElse(Stream.of())
        .map(w -> w.toLowerCase(Locale.ROOT))
        .filter(s::contains)
        .mapToInt(w -> s.lastIndexOf(w) + w.length())
        .max()
        .orElse(0);
  }

  static void blank(StringBuilder s, int from, int to) {
    s.replace(from, to, " ".repeat(to - from));
  }
}

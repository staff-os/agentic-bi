package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 组合条件是否能计算，以及追问时哪些可以沿用。说不清或不能计算的一律追问，不自行取舍。 */
final class ExtraRules {
  private static final int MAX_OPTIONS = 4;
  private static final Pattern TOTAL =
      Pattern.compile("合计|总计|一共|总共|共计|总额|总数|总量|汇总|加起来|多少|不看明细|不要明细|求和");
  private static final Pattern MORE = Pattern.compile("再|也|同时|并且");

  private ExtraRules() {}

  /** 看过明细后问「一共多少」，要的是同一批记录的合计。 */
  static boolean totals(String question, QuestionFrame previous) {
    return previous.extra().detail() != null && TOTAL.matcher(question).find();
  }

  /** 补全组合条件需要的时间和对比，返回可以执行的问题；不能计算时返回追问。 */
  static ParseOutcome settle(
      String question,
      Extra asked,
      QuestionFrame frame,
      Unsupported.Asked said,
      SemanticModel model,
      Scope scope) {
    ParseOutcome.Clarify wrong = null;
    if (asked.ratio()) {
      wrong = ratio(question, frame, model);
    } else if (asked.streak() != null) {
      return streak(question, asked.streak(), frame, said, model, scope);
    } else if (asked.ranked() != null) {
      return ranked(question, asked.ranked(), frame, said, model, scope);
    } else if (asked.either() && !frame.extra().either()) {
      wrong = ask("两个条件用「或」连接时不能只保留一个，请把完整问题再说一遍。", question);
    }
    return wrong != null ? wrong : understood(frame);
  }

  private static ParseOutcome.Understood understood(QuestionFrame f) {
    return new ParseOutcome.Understood(f.toQuery(), f, "rule");
  }

  private static ParseOutcome.@Nullable Clarify ratio(
      String question, QuestionFrame f, SemanticModel model) {
    if (f.metrics().size() != 2) {
      return ask("一次只能计算两个指标的比值，请只保留两个指标。", question);
    }
    if (f.compare() != null || f.calc() != null || !f.thresholds().isEmpty()) {
      return ask(
          "两个指标的比值还不能再做对比、占比或筛选，可以先看比值：",
          question,
          FrameText.standalone(f.compared(null).calculated(null).limited(List.of()), model));
    }
    Metric a = model.metric(f.metrics().getFirst()).orElseThrow();
    Metric b = model.metric(f.metrics().getLast()).orElseThrow();
    String scale = "^[十百千万亿]+";
    String one = a.unit().strip();
    String other = b.unit().strip();
    if (!one.equals(other) && one.replaceFirst(scale, "").equals(other.replaceFirst(scale, ""))) {
      return ask(
          "「"
              + a.name()
              + "」的单位是「"
              + one
              + "」，「"
              + b.name()
              + "」的单位是「"
              + other
              + "」，不能直接相除。可以先看原始数值：",
          question,
          FrameText.standalone(f.extended(Extra.NONE), model));
    }
    return null;
  }

  private static ParseOutcome streak(
      String question,
      Extra.Streak streak,
      QuestionFrame f,
      Unsupported.Asked said,
      SemanticModel model,
      Scope scope) {
    if (f.metrics().size() != 1) {
      return ask("连续变化一次只能看一个指标，请只保留一个指标。", question);
    }
    boolean own = Compound.periods(streak, said.today()).equals(f.dates());
    if (said.range() != null && !own
        || f.compare() != null
        || f.calc() != null
        || f.top() != null
        || !f.thresholds().isEmpty()) {
      return ask("「" + streak.text() + "」按最近的完整周期计算，还不能同时指定时间范围、对比、排名或数值条件。请去掉其他条件后重试。", question);
    }
    Function<QuestionFrame, QuestionFrame> complete =
        x ->
            new QuestionFrame(
                x.metrics(),
                x.dimensions(),
                x.filters(),
                x.excluded(),
                List.of(),
                Compound.periods(streak, said.today()),
                null,
                null,
                streak.grain(),
                null,
                null,
                null,
                false,
                List.of(),
                new Extra(x.extra().either(), x.extra().rows(), false, streak, null, null));
    if (f.dimensions().isEmpty()) {
      return ask(
          "「" + streak.text() + "」需要按一个维度逐个比较，你想看哪一个？",
          question,
          by(f, model, scope).stream()
              .map(x -> FrameText.standalone(complete.apply(x), model))
              .toArray(String[]::new));
    }
    return understood(complete.apply(f));
  }

  private static List<QuestionFrame> by(QuestionFrame f, SemanticModel model, Scope scope) {
    List<QuestionFrame> out = new ArrayList<>();
    for (String d : Unsupported.splitKeys(f.metrics(), model, scope)) {
      if (!f.filters().containsKey(d) && out.size() < MAX_OPTIONS) {
        out.add(f.with(f.metrics(), List.of(d), f.filters(), f.excluded()));
      }
    }
    return out;
  }

  private static ParseOutcome ranked(
      String question,
      String how,
      QuestionFrame f,
      Unsupported.Asked said,
      SemanticModel model,
      Scope scope) {
    boolean falls = f.ascending();
    String words = Extra.rankedText(Extra.BY_RATE, falls);
    if (f.metrics().size() != 1) {
      return ask("按变化排名一次只能看一个指标，请只保留一个指标。", question);
    }
    if (f.calc() != null || f.grain() != null) {
      return ask("按变化排名还不能和占比、日均或趋势一起使用，请去掉其中一个。", question);
    }
    if (f.dimensions().isEmpty()) {
      return ask("按变化排名需要一个分组，例如“各城市”。请补充后重试。", question);
    }
    if (f.compare() == null) {
      List<String> options = new ArrayList<>();
      String previous = TimePhrases.previous(said.range(), said.today());
      if (previous != null) {
        options.add(previous);
      }
      options.add("yoy");
      return ask(
          "「" + words + "」要和哪一期比较？",
          question,
          options.stream()
              .map(c -> text(f.compared(c), Extra.BY_RATE, model))
              .toArray(String[]::new));
    }
    boolean points = Additive.changesInPoints(f.metrics().getFirst(), model, scope);
    if (Compound.ASK.equals(how) && !points) {
      return ask(
          "变化最" + (falls ? "大的下降" : "大的增长") + "可以按幅度或按数量比较，结果可能不同，你想看哪一种？",
          question,
          text(f, Extra.BY_RATE, model),
          text(f, Extra.BY_AMOUNT, model));
    }
    return understood(f.extended(withRank(f.extra(), points ? Extra.BY_POINTS : how)));
  }

  private static String text(QuestionFrame f, String how, SemanticModel model) {
    return FrameText.standalone(f.extended(withRank(f.extra(), how)), model);
  }

  private static Extra withRank(Extra x, String how) {
    return new Extra(x.either(), x.rows(), false, null, how, null);
  }

  private static ParseOutcome.Clarify ask(String ask, String question, String... instead) {
    Set<String> options = new LinkedHashSet<>(List.of(instead));
    return new ParseOutcome.Clarify(
        ask,
        "replace",
        question,
        options.stream().map(x -> new ParseOutcome.Clarify.Option(x, x)).toList());
  }

  /**
   * 追问沿用的组合条件；只改了其中一部分、含义说不清时返回 null。
   *
   * @param metrics 追问后的指标
   * @param filters 追问后的筛选
   * @param noLimit 用户要求去掉数值条件
   */
  static @Nullable Extra carried(
      String question,
      QuestionFrame prev,
      Extra said,
      List<String> metrics,
      Map<String, List<String>> filters,
      boolean noLimit) {
    Extra old = prev.extra();
    if (old.either() && !said.either() && !filters.equals(prev.filters())) {
      return null;
    }
    boolean sameMetrics = metrics.equals(prev.metrics());
    boolean plain = said.streak() == null && said.ranked() == null && !said.ratio();
    Extra.Detail detail =
        said.detail() == null && sameMetrics && plain && stillListed(question)
            ? old.detail()
            : said.detail();
    // 逐条列出，或者说了新的计算方式时，原来的计算方式不再沿用。
    boolean kept = plain && detail == null;
    return new Extra(
        said.either() || old.either(),
        noLimit ? said.rows() : rows(question, old, said),
        said.ratio() || old.ratio() && sameMetrics && kept,
        kept && !TOTAL.matcher(question).find() ? old.streak() : said.streak(),
        kept && !question.matches("(?s).*(?:不对比|不排名|最[高低多少大小]).*") ? old.ranked() : said.ranked(),
        detail);
  }

  /** 原来对单条记录的条件：说了同一个字段，或者没说「再」「并且」时换成新的。 */
  private static List<Extra.RowLimit> rows(String question, Extra old, Extra said) {
    if (said.rows().isEmpty()) {
      return old.rows();
    }
    List<Extra.RowLimit> rows = new ArrayList<>();
    if (MORE.matcher(question).find()) {
      old.rows().stream()
          .filter(r -> said.rows().stream().noneMatch(x -> x.field().equals(r.field())))
          .forEach(rows::add);
    }
    rows.addAll(said.rows());
    return rows;
  }

  /** 没有要求合计、分组或对比时，明细的追问仍然是明细。 */
  private static boolean stillListed(String question) {
    return !TOTAL.matcher(question).find()
        && !question.matches("(?s).*(?:按|各|每个|趋势|环比|同比|占比|日均|排名|最[高低多少大小]).*");
  }
}

package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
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
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final int MAX_OPTIONS = 4;
    private static final Pattern TOTAL = Pattern.compile(LEXICON.alternatives("aggregate.total"));
    private static final Pattern MORE = Pattern.compile("再|也|同时|并且");

    private ExtraRules() {}

    /** 看过明细后问「一共多少」，要的是同一批记录的合计。 */
    static boolean totals(String question, QuestionFrame previous) {
        return previous.extra().detail() != null && TOTAL.matcher(question).find();
    }

    /** 看过明细后说「按配件汇总数量」，没有另说时间和筛选，要汇总的就是刚列出的那些记录。 */
    static boolean summed(
            String question, RuleBasedQuestionParser.Mentions m, QuestionFrame previous) {
        return previous.extra().detail() != null
                && question.contains("汇总")
                && !m.metrics().isEmpty()
                && m.filters().isEmpty()
                && m.range() == null;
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
        if (asked.streak() != null) {
            return streak(question, asked.streak(), frame, said, model, scope);
        } else if (asked.either() && !frame.extra().either()) {
            wrong = ask("两个条件用「或」连接时不能只保留一个，请把完整问题再说一遍。", question);
        }
        return wrong != null ? wrong : understood(frame);
    }

    private static ParseOutcome.Understood understood(QuestionFrame f) {
        return new ParseOutcome.Understood(f.toQuery(), f, "rule");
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
        boolean own = Compound.periods(streak, said.today().date()).equals(f.dates());
        if (said.range() != null && !own
                || f.compare() != null
                || f.calc() != null
                || f.top() != null
                || f.extra().days() != null
                || !f.thresholds().isEmpty()) {
            return ask(
                    "「" + streak.text() + "」按最近的完整周期计算，还不能同时指定时间范围、对比、排名或数值条件。请去掉其他条件后重试。",
                    question);
        }
        Function<QuestionFrame, QuestionFrame> complete =
                x ->
                        new QuestionFrame(
                                x.metrics(),
                                x.dimensions(),
                                x.filters(),
                                x.excluded(),
                                List.of(),
                                Compound.periods(streak, said.today().date()),
                                null,
                                null,
                                streak.grain(),
                                null,
                                null,
                                null,
                                false,
                                null,
                                List.of(),
                                new Extra(
                                        x.extra().either(),
                                        x.extra().rows(),
                                        streak,
                                        null,
                                        null,
                                        null));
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

    /** 只有一个合计，没有可以比较高低的分组或时间。「是不是华东最高」给出数字即可。 */
    static boolean single(String question, QuestionFrame f) {
        return !Unsupported.YES_NO.matcher(question).find()
                && f.dimensions().isEmpty()
                && f.grain() == null
                && f.extra().detail() == null;
    }

    /** 「上周GMV最高」没说在什么里面最高。直接给合计会忽略「最高」，因此先问清楚。 */
    static ParseOutcome.Clarify ungrouped(
            String question, String end, QuestionFrame f, SemanticModel model, Scope scope) {
        boolean lowest = Extra.LOWEST.equals(end);
        List<QuestionFrame> choices =
                new ArrayList<>(
                        by(f, model, scope).stream()
                                .limit(MAX_OPTIONS - 1)
                                .map(x -> x.ranked(Ranking.DEFAULT, lowest))
                                .toList());
        Dates dates = f.dates();
        boolean oneDay =
                dates == null
                        ? "yesterday".equals(f.range()) || "today".equals(f.range())
                        : dates.start().equals(dates.end());
        if (!oneDay) {
            choices.add(f.grained("day").extended(f.extra().withSorted(end)));
        }
        return ask(
                "比较高低需要有分组或日期，你想看哪一种？",
                question,
                choices.stream().map(x -> FrameText.standalone(x, model)).toArray(String[]::new));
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
     * @param computed 用户说了比例或按变化排名
     */
    static @Nullable Extra carried(
            String question,
            QuestionFrame prev,
            Extra said,
            List<String> metrics,
            Map<String, List<String>> filters,
            boolean noLimit,
            boolean computed) {
        Extra old = prev.extra();
        if (old.either() && !said.either() && !filters.equals(prev.filters())) {
            return null;
        }
        boolean sameMetrics = metrics.equals(prev.metrics());
        boolean plain = said.streak() == null && !computed;
        Extra.Detail detail =
                said.detail() == null && sameMetrics && plain && stillListed(question)
                        ? old.detail()
                        : said.detail();
        // 逐条列出，或者说了新的计算方式时，原来的计算方式不再沿用。
        boolean kept = plain && detail == null;
        return new Extra(
                said.either() || old.either(),
                noLimit ? said.rows() : rows(question, old, said),
                kept && !TOTAL.matcher(question).find() ? old.streak() : said.streak(),
                detail,
                said.days() != null || HolidayPhrases.EVERY_DAY.matcher(question).find()
                        ? said.days()
                        : old.days(),
                said.sorted() != null
                                || computed
                                || RuleBasedQuestionParser.TREND.matcher(question).find()
                        ? said.sorted()
                        : old.sorted());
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
                && !question.matches(LEXICON.expand("(?s).*(?:{{aggregate.scope}}|最[高低多少大小]).*"));
    }
}

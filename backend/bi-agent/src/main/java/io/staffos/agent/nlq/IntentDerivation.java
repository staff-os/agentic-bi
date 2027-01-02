package io.staffos.agent.nlq;

import io.staffos.agent.nlq.IntentBindings.VerificationException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 从原文独立提取计算要求。指标名和引号内的值不能授权新增公式或过滤条件。 */
record IntentDerivation(
        String text,
        String plain,
        List<Hit> hits,
        @Nullable QuestionFrame previous,
        Extra.@Nullable Streak streak) {
    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final Vocabulary FOREIGN = QUERY.except("zh");
    private static final Pattern SORT =
            LanguageWindow.words(QUERY.rx("sort.ascending") + "|" + QUERY.rx("sort.descending"));
    private static final Pattern RANK =
            LanguageWindow.words(
                    FOREIGN.expand("({{rank.top}}|{{rank.bottom}}) *([1-9][0-9]{0,2})"));

    static IntentDerivation read(
            String question, SemanticModel model, Scope scope, @Nullable QuestionFrame previous) {
        String text = LanguageInput.read(question).text();
        var hits = new SemanticSearch().mentions(model, text, scope);
        String plain = RuleBasedQuestionParser.without(text, hits, Kind.METRIC);
        var compound = Compound.read(plain);
        var expected = compound.streak();
        if (expected != null && Compound.read(compound.rest()).streak() != null) {
            throw new VerificationException("请只指定一种连续变化条件");
        }
        if (IntentFilterBinder.hasDerivedDropCue(plain) && plain.contains("连续")) {
            expected = null;
        } else if (expected == null && previous != null) {
            expected = previous.extra().streak();
        }
        return new IntentDerivation(text, compound.rest(), hits, previous, expected);
    }

    Extra.Streak requireStreak(String expr, List<String> metrics, List<String> groups) {
        if (streak == null
                || metrics.size() != 1
                || groups.isEmpty()
                || !streak.expr(metrics.getFirst()).replace(" ", "").equals(expr)) {
            throw new VerificationException("连续变化的指标、期数或方向不符合原问");
        }
        return streak;
    }

    /** 复用变化门槛语法，仅将已识别的派生比较分配给汇总校验。 */
    static boolean comparisonLimit(
            String clause, List<Metric> metrics, SemanticModel model, Scope scope) {
        var source = read(clause, model, scope, null);
        var keys = metrics.stream().map(Metric::key).toList();
        return Conditions.read(
                        source.text(),
                        source.plain(),
                        source.hits(),
                        keys,
                        null,
                        null,
                        model,
                        scope)
                .thresholds()
                .stream()
                .anyMatch(Threshold::ofChange);
    }

    QuestionFrame check(
            QuestionFrame frame,
            List<Threshold> submitted,
            SemanticModel model,
            Scope scope,
            Day day) {
        checkGroupsAndRank(frame, model, scope);
        checkMetrics(frame, model);
        checkFormula(frame, model, scope, day);
        var noTime = TimePhrases.without(plain, day);
        var conditions =
                Conditions.read(
                        text, noTime, hits, frame.metrics(), frame.calc(), null, model, scope);
        var explicit = new java.util.ArrayList<>(conditions.thresholds());
        if (!submitted.stream().filter(Threshold::ofChange).allMatch(explicit::remove)) {
            throw new VerificationException("对比门槛缺少原问证据");
        }
        // 混合查询中的普通数值已由筛选绑定器逐条分配给行或汇总，派生门槛始终作用于汇总。
        if (conditions.thresholds().stream()
                .filter(t -> t.kind() != null || frame.extra().rows().isEmpty())
                .anyMatch(t -> !frame.thresholds().contains(t))) {
            throw new VerificationException("不能省略或修改汇总筛选条件");
        }
        if (!ordering(noTime, frame, previous, conditions)) {
            throw new VerificationException("排序、排名依据或返回条数与原问不一致");
        }
        return checkStreak(frame, day);
    }

    /** 本地多语言语法须解释整句，命中一个指标不足以解释业务主体。 */
    boolean unresolvedForeign(
            QuestionFrame frame, SemanticModel model, Scope scope, QueryService queries) {
        var catalog = new LanguageCatalog(model, scope, false);
        var dataset = catalog.common(frame.metrics());
        var window = LanguageWindow.read(text, queries.today(), catalog);
        if (dataset == null
                || window == null
                || previous == null && catalog.measures(text).isEmpty()) {
            return true;
        }
        var request =
                LanguageRequest.read(
                        window.remaining(), catalog, frame.metrics(), catalog.dimensions(dataset));
        return request == null || !request.predicates().isEmpty();
    }

    private void checkGroupsAndRank(QuestionFrame frame, SemanticModel model, Scope scope) {
        var groups = new LinkedHashSet<String>();
        var catalog = new LanguageCatalog(model, scope, false);
        var visible =
                model.dimensions().stream()
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .toList();
        for (var h : catalog.groups(text, visible)) {
            if (!GroupingTerms.excluded(text, text.substring(h.start(), h.end()))
                    && !text.substring(h.end()).matches("(?s)^的?(?:条件|筛选|过滤|限制).*")
                    && !GroupingTerms.onlyFilter(text, h.key(), model)) {
                groups.add(h.key());
            }
        }
        if (previous != null
                && (groups.isEmpty() || GroupingTerms.ADDITIVE.matcher(text).find())
                && !IntentFilterBinder.hasGroupDropCue(text)) {
            previous.dimensions().stream()
                    .filter(key ->
                            !model.dimension(key)
                                    .map(d -> GroupingTerms.removed(text, d))
                                    .orElse(true))
                    .forEach(groups::add);
        }
        if (!groups.equals(new LinkedHashSet<>(frame.dimensions()))) {
            throw new VerificationException("分组维度与原问不一致");
        }
        if (frame.top() != null
                && frame.metrics().size() > 1
                && !QuestionFrame.RATIO.equals(frame.calc())) {
            var first =
                    Ranking.first(
                                    new LinkedHashSet<>(frame.metrics()),
                                    hits,
                                    text.toLowerCase(Locale.ROOT),
                                    Ranking.of(text).at())
                            .getFirst();
            if (!first.equals(frame.metrics().getFirst())) {
                throw new VerificationException("排名指标与原问不一致");
            }
        }
    }

    private void checkMetrics(QuestionFrame frame, SemanticModel model) {
        var requested =
                hits.stream()
                        .filter(h -> h.kind() == Kind.METRIC)
                        .map(Hit::key)
                        .distinct()
                        .toList();
        // 条件中的指标可能只描述筛选字段。指代从上轮结果的顺序解析。
        var ref = Pattern.compile("(?:看|取)(前者|后者|[前后]一个)").matcher(plain);
        if (previous != null && ref.find()) {
            var old = previous.metrics();
            if (old.size() != 2
                    || !frame.metrics()
                            .equals(List.of(old.get(ref.group(1).startsWith("前") ? 0 : 1)))
                    || ref.find()) {
                throw new VerificationException("追问中的指标指代不一致");
            }
        } else if (previous != null
                && (requested.isEmpty()
                        || frame.extra().rows().isEmpty() && frame.thresholds().isEmpty())
                && !FollowUps.metrics(text, requested, previous).equals(frame.metrics())) {
            throw new VerificationException("追问中的指标与上轮及本次修改不一致");
        }
        for (var key : requested) {
            if (frame.metrics().contains(key)) {
                continue;
            }
            var metric = model.metric(key).orElseThrow();
            var c = IntentCatalogContext.defaultCaliber(model, metric);
            var agg = c == null ? null : c.aggregation();
            if (agg == null
                    || frame.extra().rows().stream()
                            .noneMatch(r -> r.field().equals(agg.field()))) {
                throw new VerificationException("候选指标与原问不一致");
            }
        }
        var allowed = new LinkedHashSet<>(requested);
        if (previous != null) {
            allowed.addAll(previous.metrics());
        }
        if (!requested.isEmpty() && !allowed.containsAll(frame.metrics())) {
            throw new VerificationException("候选包含未要求的指标");
        }
    }

    static boolean ordering(
            String text,
            QuestionFrame frame,
            @Nullable QuestionFrame previous,
            Conditions conditions) {
        var rank = Ranking.of(text.replaceAll("[前后]一个(?!名)", "")).by(conditions.rank());
        Integer count = rank.top();
        boolean ascending = rank.ascending();
        var number = RANK.matcher(text);
        if (count == null && number.find()) {
            count = Integer.valueOf(number.group(2));
            ascending = QUERY.is("rank.bottom", number.group(1));
        }
        var sort = SORT.matcher(text);
        Boolean direction = SpokenOrder.mentioned(text);
        if (sort.find()) {
            direction = QUERY.is("sort.ascending", sort.group());
            if (sort.find()) {
                return false;
            }
        }
        if (count != null) {
            if (!count.equals(frame.top()) || !Objects.equals(frame.by(), conditions.rankedBy())) {
                return false;
            }
            if (direction != null) {
                ascending = direction;
            } else if (previous != null
                    && !IntentFilterBinder.hasOrderDropCue(text)
                    && Objects.equals(previous.by(), frame.by())
                    && previous.top() != null
                    && text.matches(".*前[0-9一二两三四五六七八九十]+名?[。?？]?$")) {
                ascending = previous.ascending();
            }
            return ascending == frame.ascending();
        }
        return orderWithoutNewLimit(text, frame, previous, direction);
    }

    private static boolean orderWithoutNewLimit(
            String text,
            QuestionFrame frame,
            @Nullable QuestionFrame previous,
            @Nullable Boolean direction) {
        var top = frame.top();
        var sorted = frame.extra().sorted();
        if (top != null) {
            return previous != null
                    && !IntentFilterBinder.hasOrderDropCue(text)
                    && Objects.equals(previous.by(), frame.by())
                    && top.equals(previous.top())
                    && frame.ascending() == (direction == null ? previous.ascending() : direction);
        }
        if (direction != null) {
            return (direction ? Extra.LOWEST : Extra.HIGHEST).equals(sorted);
        }
        var end = Ranking.end(text);
        if (end != null) {
            return end.equals(sorted);
        }
        if (previous != null && !IntentFilterBinder.hasOrderDropCue(text)) {
            return previous.top() == null && Objects.equals(previous.extra().sorted(), sorted);
        }
        return sorted == null;
    }

    private QuestionFrame checkStreak(QuestionFrame frame, Day day) {
        if (!Objects.equals(streak, frame.extra().streak())) {
            throw new VerificationException("不能省略或修改连续变化条件");
        }
        if (streak == null) {
            return frame;
        }
        if (frame.grain() != null && !streak.grain().equals(frame.grain())
                || frame.calc() != null
                || frame.compare() != null
                || frame.top() != null
                || frame.extra().days() != null
                || !frame.thresholds().isEmpty()
                || previous != null
                        && previous.extra().streak() != null
                        && !previous.metrics().equals(frame.metrics())) {
            throw new VerificationException("连续变化的指标或统计周期不一致");
        }
        var periods = Compound.periods(streak, day.date());
        if (frame.range() != null || frame.dates() != null && !periods.equals(frame.dates())) {
            throw new VerificationException("连续变化必须使用最近的完整周期");
        }
        return frame.edit().grain(streak.grain()).period(periods, null, null).build();
    }

    private void checkFormula(QuestionFrame frame, SemanticModel model, Scope scope, Day day) {
        var ratio = Ratio.find(text, plain, hits, previous, day);
        if (ratio == null && Arithmetic.find(text, plain) != null) {
            throw new VerificationException("未支持的运算不能改为仅列出原指标");
        }
        if (IntentFilterBinder.hasDerivedDropCue(plain)) {
            if (frame.calc() != null) {
                throw new VerificationException("不能恢复已取消的计算");
            }
            return;
        }
        var said = Calculations.read(plain, TimePhrases.without(plain, day));
        var rest = RuleBasedQuestionParser.without(said.rest(), hits, null);
        if (Leftover.computed(rest, frame.compare() != null) != null) {
            throw new VerificationException("原问中的计算要求未被完整表达");
        }
        String requested = said.calc();
        if (ratio != null) {
            said = said.dividing(ratio.ranked(Ranking.of(text).at(), text, hits));
            if (!ratio.metrics().equals(frame.metrics())) {
                throw new VerificationException("分子分母或计算范围与原问不一致");
            }
            requested = QuestionFrame.RATIO;
        } else if (pair(frame.metrics())) {
            if (frame.top() != null) {
                throw new VerificationException("无法核实比率表达的排名依据");
            }
            requested = QuestionFrame.RATIO;
        } else if (requested == null && !said.none() && previous != null) {
            requested = previous.calc();
            if (requested != null && !previous.metrics().equals(frame.metrics())) {
                throw new VerificationException("不能将上一轮计算直接套用到其他指标");
            }
        }
        if (!Objects.equals(requested, frame.calc())
                || Calculations.check(text, frame, said, model, scope) != null) {
            throw new VerificationException("派生计算与原问或上一轮确认的公式不一致");
        }
    }

    private boolean pair(List<String> metrics) {
        var names = hits.stream().filter(h -> h.kind() == Kind.METRIC).toList();
        if (metrics.size() != 2
                || names.size() != 2
                || !names.stream().map(Hit::key).toList().containsAll(metrics)) {
            return false;
        }
        int left = names.getFirst().key().equals(metrics.getFirst()) ? 0 : 1;
        String a = Pattern.quote(names.get(left).matchedText());
        String b = Pattern.quote(names.get(1 - left).matchedText());
        String pair = "(?iu)%s\\s*%s\\s*%s";
        String phrase =
                pair.formatted(a, QUERY.rx("binary.pair"), b)
                        + "的?比率|"
                        + pair.formatted(a, QUERY.except("zh", "und").rx("binary.divide"), b);
        var m = Pattern.compile(phrase).matcher(text);
        if (!m.find() || text.substring(0, m.start()).matches("(?s).*[+×*/÷－-]\\s*")) {
            return false;
        }
        String tail = text.substring(m.end()).replaceFirst("[？?。]$", "").strip();
        return tail.isEmpty() || NumericComparison.expression(false).matcher(tail).matches();
    }
}

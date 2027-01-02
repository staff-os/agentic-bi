package io.staffos.agent.nlq;

import static io.staffos.agent.nlq.SemanticIntentVerifier.require;

import io.staffos.agent.nlq.Extra.Streak;
import io.staffos.agent.nlq.IntentBindings.VerificationException;
import io.staffos.agent.nlq.SemanticIntent.HavingCondition;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** 从原文独立提取计算要求。指标名和引号内的值不能授权新增公式或过滤条件。 */
record IntentDerivation(
        LanguageInput input,
        String text,
        String plain,
        List<Hit> hits,
        SemanticModel model,
        Scope scope,
        @Nullable QuestionFrame previous,
        @Nullable Streak streak) {
    record LimitScope(@Nullable String compare, @Nullable String calc, IntentDerivation evidence) {}

    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final Pattern SORT =
            LanguageWindow.words(QUERY.rx("sort.ascending") + "|" + QUERY.rx("sort.descending"));
    private static final Pattern RANK =
            LanguageWindow.words(
                    QUERY.except("zh").expand("({{rank.top}}|{{rank.bottom}}) *([1-9][0-9]{0,2})"));
    private static final Pattern GROUP_CUE =
            Pattern.compile(
                    "(?iu)(?:按照?|各个?|每个?|不同|拆分|细分|分组)\\s*$|" + QUERY.rx("group.by") + "\\s*$");

    static IntentDerivation read(String q, SemanticModel m, Scope s, @Nullable QuestionFrame prev) {
        var in = LanguageInput.read(q);
        var hits = new SemanticSearch().mentions(m, in.text(), s);
        var compound = Compound.read(RuleBasedQuestionParser.without(in.text(), hits, Kind.METRIC));
        var exp = compound.streak();
        require(exp == null || Compound.read(compound.rest()).streak() == null, "请只指定一种连续变化条件");
        if (IntentFilterBinder.hasDerivedDropCue(compound.rest()) && in.text().contains("连续")) {
            exp = null;
        } else if (exp == null && prev != null) {
            exp = prev.extra().streak();
        }
        return new IntentDerivation(in, in.text(), compound.rest(), hits, m, s, prev, exp);
    }

    Streak requireStreak(String expr, List<String> metrics, List<String> groups) {
        require(
                streak != null
                        && metrics.size() == 1
                        && !groups.isEmpty()
                        && streak.expr(metrics.getFirst()).replace(" ", "").equals(expr),
                "连续变化的指标、期数或方向不符合原问");
        return Objects.requireNonNull(streak);
    }

    static boolean lacksMetric(RuleBasedQuestionParser.Mentions m, Turn t) {
        String u = m.said().unread();
        return m.said().conditions().unclear() != null
                || t.previous() == null
                        && m.metrics().isEmpty()
                        && Leftover.words(u).isEmpty()
                        && !MetricRequirements.MEASURE.matcher(u).find();
    }

    static boolean foreignExcluded(String q, String word) {
        String p = "(?iu)(?:" + QUERY.rx("filter.exclude") + ")[^,.，。]*?" + Pattern.quote(word);
        return Pattern.compile(p).matcher(q).find();
    }

    static List<Threshold> havingLimits(@Nullable LimitScope ls, List<Metric> ms, Day day) {
        if (ls == null) {
            return List.of();
        }
        var e = ls.evidence();
        var r = Ratio.find(e.text, e.plain, e.hits, e.previous, day);
        var ks = ms.stream().map(Metric::key).toList();
        var nt = TimePhrases.without(e.plain, day);
        return Conditions.read(e.text, nt, e.hits, ks, ls.calc(), r, e.model, e.scope).thresholds();
    }

    static void verifyGroupBound(
            @Nullable LimitScope ls,
            List<Metric> all,
            List<HavingCondition> totals,
            List<Threshold> changes,
            String prefix,
            String op,
            BigDecimal val,
            String unit,
            String tail) {
        if (consumeChange(changes, op, val, unit, tail)) {
            return;
        }
        String lb = prefix.stripTrailing().toLowerCase(Locale.ROOT);
        var ms = all.stream().filter(m -> endsWithMetric(lb, m)).toList();
        var fields = new LinkedHashSet<String>();
        boolean ratio =
                ls != null
                                && QuestionFrame.RATIO.equals(ls.calc())
                                && lb.matches(".*(?:比率|比值|比例|(?:/|÷|除以).+)$")
                        || ms.isEmpty() && all.size() == 2 && lb.matches(".*(?:比率|比值|比例)$");
        String exp = null;
        if (ratio) {
            fields.add(QuestionFrame.RATIO_COLUMN);
        } else {
            ms = ms.isEmpty() && all.size() == 1 && lb.endsWith("总额") ? all : ms;
            require(ms.size() == 1, "汇总门槛没有唯一指标");
            var m = ms.getFirst();
            fields.add(m.key());
            fields.addAll(RecordLanguage.names(m));
            exp = SpokenMetrics.unit(m);
        }
        var amt = scale(val, unit, exp);
        for (var h : totals) {
            if (op.equals(h.op())
                    && fields.contains(h.field())
                    && amt.compareTo(scale(h.value(), h.unit(), exp)) == 0) {
                totals.remove(h);
                return;
            }
        }
        throw new VerificationException("汇总门槛与原文不一致");
    }

    private static boolean endsWithMetric(String lb, Metric m) {
        return lb.endsWith(m.key().toLowerCase(Locale.ROOT))
                || RecordLanguage.names(m).stream()
                        .anyMatch(s -> lb.endsWith(s.toLowerCase(Locale.ROOT)));
    }

    private static BigDecimal scale(BigDecimal val, @Nullable String unit, @Nullable String exp) {
        return exp == null
                ? SemanticIntentVerifier.normalizeDerivedUnit(val, unit, false)
                : IntentFilterBinder.convertUnitIfPresent(val, unit, exp);
    }

    private static boolean consumeChange(
            List<Threshold> changes, String op, BigDecimal val, String unit, String tail) {
        String s = (unit + tail.stripLeading()).toLowerCase(Locale.ROOT);
        var scaled =
                s.matches("^(?:%|％|个?百分点|pp).*")
                        ? val.movePointLeft(2)
                        : unit.isBlank() ? val : null;
        return scaled != null
                && changes.stream()
                        .filter(t -> op.equals(t.op()) && scaled.compareTo(t.value()) == 0)
                        .findFirst()
                        .map(changes::remove)
                        .orElse(false);
    }

    QuestionFrame check(QuestionFrame f, List<Threshold> submitted, Day day) {
        checkGroupsAndRank(f);
        var ratio = checkFormula(f, day);
        var noTime = TimePhrases.without(plain, day);
        var c = Conditions.read(text, noTime, hits, f.metrics(), f.calc(), ratio, model, scope);
        require(c.unclear() == null, "请明确数值或变化门槛条件");
        checkMetrics(f, noTime, c);
        var explicit = new ArrayList<>(c.thresholds());
        require(
                submitted.stream().filter(Threshold::ofChange).allMatch(explicit::remove),
                "对比门槛缺少原问证据");
        require(
                c.thresholds().stream()
                        .filter(t -> t.kind() != null || !coveredByRow(t, f.extra().rows(), model))
                        .allMatch(f.thresholds()::contains),
                "不能省略或修改汇总筛选条件");
        require(ordering(noTime, f, previous, c), "排序、排名依据或返回条数与原问不一致");
        return checkStreak(f, day);
    }

    boolean unresolvedForeign(QuestionFrame f, QueryService qs) {
        var cat = new LanguageCatalog(model, scope, false);
        var ds = cat.common(f.metrics());
        var win = LanguageWindow.read(text, qs.today(), cat);
        if (ds == null || win == null || previous == null && cat.measures(text).isEmpty()) {
            return true;
        }
        var req = LanguageRequest.read(win.remaining(), cat, f.metrics(), cat.dimensions(ds));
        var members = req == null ? null : new LanguageMembers(cat, ds, qs, true, input);
        return req == null
                || req.predicates().stream()
                        .anyMatch(p -> {
                            var mem = members.resolve(p.key(), List.of(p.value()));
                            var vals = p.negative() ? f.excluded() : f.filters();
                            return mem == null
                                    || !vals.getOrDefault(mem.key(), List.of())
                                            .containsAll(mem.values());
                        });
    }

    private void checkGroupsAndRank(QuestionFrame f) {
        var groups = new LinkedHashSet<String>();
        var vis =
                model.dimensions().stream()
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .toList();
        for (var h : new LanguageCatalog(model, scope, false).groups(plain, vis)) {
            boolean bound = f.filters().containsKey(h.key()) || f.excluded().containsKey(h.key());
            String after = plain.substring(h.end());
            boolean exp =
                    GROUP_CUE.matcher(plain.substring(0, h.start())).find()
                            || after.matches("(?s)^(?:分组|分别|拆分|细分).*");
            if (!removed(h.key(), false)
                    && !after.matches("(?s)^的?(?:条件|筛选|过滤|限制).*")
                    && !GroupingTerms.onlyFilter(text, h.key(), model)
                    && (!bound || exp)) {
                groups.add(h.key());
            }
        }
        if (previous != null
                && !IntentFilterBinder.hasGroupDropCue(text)
                && (groups.isEmpty() || GroupingTerms.ADDITIVE.matcher(text).find())) {
            previous.dimensions().stream().filter(k -> !removed(k, true)).forEach(groups::add);
        }
        require(groups.equals(new LinkedHashSet<>(f.dimensions())), "分组维度与原问不一致");
        if (f.top() != null && f.metrics().size() > 1 && !QuestionFrame.RATIO.equals(f.calc())) {
            var low = text.toLowerCase(Locale.ROOT);
            var ms = new LinkedHashSet<>(f.metrics());
            var first = Ranking.first(ms, hits, low, Ranking.of(text).at()).getFirst();
            require(first.equals(f.metrics().getFirst()), "排名指标与原问不一致");
        }
    }

    private boolean removed(String key, boolean missing) {
        return model.dimension(key).map(d -> GroupingTerms.removed(text, d)).orElse(missing);
    }

    private void checkMetrics(QuestionFrame f, String noTime, Conditions c) {
        var mentions = new LanguageCatalog(model, scope, false).measures(text);
        var seen = mentions.stream().map(LanguageCatalog.Mention::key).toList();
        var mHits = hits.stream().filter(h -> h.kind() == Kind.METRIC).map(Hit::key);
        var req = Stream.concat(mHits, seen.stream()).distinct().toList();
        var out = new LinkedHashSet<String>();
        for (var m : mentions) {
            if (!conditionOnlyHit(m.key(), m.end(), f, noTime, c)) {
                out.add(m.key());
            }
        }
        req.stream().filter(k -> !seen.contains(k)).forEach(out::add);
        var ref = Pattern.compile("(?:看|取)(前者|后者|[前后]一个)").matcher(plain);
        if (previous != null && ref.find()) {
            var old = previous.metrics();
            var idx = ref.group(1).startsWith("前") ? 0 : 1;
            require(
                    old.size() == 2 && !ref.find() && f.metrics().equals(List.of(old.get(idx))),
                    "追问中的指标指代不一致");
        } else if (previous != null) {
            require(
                    FollowUps.metrics(text, List.copyOf(out), previous).equals(f.metrics()),
                    "追问中的指标与上轮及本次修改不一致");
        }
        req.forEach(k -> require(f.metrics().contains(k) || matchesRowField(k, f), "候选指标与原问不一致"));
        var allowed = new LinkedHashSet<>(req);
        if (previous != null) {
            allowed.addAll(previous.metrics());
        }
        require(
                req.isEmpty() && previous == null || allowed.containsAll(f.metrics()),
                "候选包含未要求的指标");
    }

    private boolean conditionOnlyHit(
            String key, int end, QuestionFrame f, String noTime, Conditions c) {
        String rest = c.rest();
        if (noTime.length() == rest.length()) {
            int pos = end;
            while (pos < noTime.length() && " 的总额合计".indexOf(noTime.charAt(pos)) >= 0) {
                pos++;
            }
            if (pos < noTime.length()
                    && noTime.charAt(pos) != ' '
                    && rest.charAt(pos) == ' '
                    && (f.thresholds().stream().anyMatch(t -> t.metric().equals(key))
                            || matchesRowField(key, f))) {
                return true;
            }
        }
        String tail = text.substring(end).stripLeading().replaceFirst("^(?:的|总额|合计)+", "");
        return matchesRowField(key, f)
                && NumericComparison.expression(false).matcher(tail).lookingAt();
    }

    private static @Nullable String rowField(String key, SemanticModel m) {
        var c = m.metric(key).map(x -> IntentCatalogContext.defaultCaliber(m, x)).orElse(null);
        var a = c == null ? null : c.aggregation();
        return a == null ? null : a.field();
    }

    private boolean matchesRowField(String key, QuestionFrame f) {
        var field = rowField(key, model);
        return field != null && f.extra().rows().stream().anyMatch(r -> r.field().equals(field));
    }

    static boolean coveredByRow(Threshold t, List<Extra.RowLimit> rows, SemanticModel m) {
        var field = rowField(t.metric(), m);
        return field != null
                && rows.stream()
                        .anyMatch(r ->
                                r.field().equals(field)
                                        && r.op().equals(t.op())
                                        && r.value().compareTo(t.value()) == 0);
    }

    static boolean ordering(
            String text, QuestionFrame f, @Nullable QuestionFrame prev, Conditions c) {
        var rank = Ranking.of(text.replaceAll("[前后]一个(?!名)", "")).by(c.rank());
        Integer cnt = rank.top();
        boolean asc = rank.ascending();
        var num = RANK.matcher(text);
        if (cnt == null && num.find()) {
            cnt = Integer.valueOf(num.group(2));
            asc = QUERY.is("rank.bottom", num.group(1));
        }
        var sort = SORT.matcher(text);
        Boolean dir = SpokenOrder.mentioned(text);
        if (sort.find()) {
            dir = QUERY.is("sort.ascending", sort.group());
            if (sort.find()) {
                return false;
            }
        }
        if (cnt != null) {
            if (!cnt.equals(f.top()) || !Objects.equals(f.by(), c.rankedBy())) {
                return false;
            }
            if (dir != null) {
                asc = dir;
            } else if (prev != null
                    && !IntentFilterBinder.hasOrderDropCue(text)
                    && Objects.equals(prev.by(), f.by())
                    && prev.top() != null
                    && text.matches(".*前[0-9一二两三四五六七八九十]+名?[。?？]?$")) {
                asc = prev.ascending();
            }
            return asc == f.ascending();
        }
        return orderWithoutNewLimit(text, f, prev, dir);
    }

    private static boolean orderWithoutNewLimit(
            String text, QuestionFrame f, @Nullable QuestionFrame prev, @Nullable Boolean dir) {
        boolean keep = prev != null && !IntentFilterBinder.hasOrderDropCue(text);
        var top = f.top();
        if (top != null) {
            return keep
                    && Objects.equals(prev.by(), f.by())
                    && top.equals(prev.top())
                    && f.ascending() == (dir == null ? prev.ascending() : dir);
        }
        if (keep
                && prev.top() != null
                && (!f.dimensions().isEmpty() || f.grain() != null)
                && IntentOrder.canInheritTop(prev, f.metrics(), f.compare(), f.calc())) {
            return false;
        }
        var sorted = f.extra().sorted();
        var end = dir != null ? (dir ? Extra.LOWEST : Extra.HIGHEST) : Ranking.end(text);
        return end != null
                ? end.equals(sorted)
                : keep ? Objects.equals(prev.extra().sorted(), sorted) : sorted == null;
    }

    private QuestionFrame checkStreak(QuestionFrame f, Day day) {
        require(Objects.equals(streak, f.extra().streak()), "不能省略或修改连续变化条件");
        if (streak == null) {
            return f;
        }
        boolean plainFrame =
                f.calc() == null
                        && f.compare() == null
                        && f.top() == null
                        && f.extra().days() == null
                        && f.thresholds().isEmpty();
        boolean same =
                previous == null
                        || previous.extra().streak() == null
                        || previous.metrics().equals(f.metrics());
        require(
                plainFrame && same && (f.grain() == null || streak.grain().equals(f.grain())),
                "连续变化的指标或统计周期不一致");
        var periods = Compound.periods(streak, day.date());
        require(
                f.range() == null && (f.dates() == null || periods.equals(f.dates())),
                "连续变化必须使用最近的完整周期");
        return f.edit().grain(streak.grain()).period(periods, null, null).build();
    }

    private @Nullable Ratio checkFormula(QuestionFrame f, Day day) {
        var ratio = Ratio.find(text, plain, hits, previous, day);
        require(ratio != null || Arithmetic.find(text, plain) == null, "未支持的运算不能改为仅列出原指标");
        if (IntentFilterBinder.hasDerivedDropCue(plain)) {
            require(f.calc() == null, "不能恢复已取消的计算");
            return null;
        }
        var said = Calculations.read(plain, TimePhrases.without(plain, day));
        var rest = RuleBasedQuestionParser.without(said.rest(), hits, null);
        require(Leftover.computed(rest, f.compare() != null) == null, "原问中的计算要求未被完整表达");
        String req = said.calc();
        if (ratio != null) {
            said = said.dividing(ratio.ranked(Ranking.of(text).at(), text, hits));
            require(ratio.metrics().equals(f.metrics()), "分子分母或计算范围与原问不一致");
            req = QuestionFrame.RATIO;
        } else if (pair(f.metrics())) {
            require(f.top() == null, "无法核实比率表达的排名依据");
            req = QuestionFrame.RATIO;
        } else if (req == null && !said.none() && previous != null) {
            req = previous.calc();
            require(req == null || previous.metrics().equals(f.metrics()), "不能将上一轮计算直接套用到其他指标");
        }
        require(
                Objects.equals(req, f.calc())
                        && Calculations.check(text, f, said, model, scope) == null,
                "派生计算与原问或上一轮确认的公式不一致");
        return ratio;
    }

    private boolean pair(List<String> ms) {
        var names = hits.stream().filter(h -> h.kind() == Kind.METRIC).toList();
        if (ms.size() != 2
                || names.size() != 2
                || !names.stream().map(Hit::key).toList().containsAll(ms)) {
            return false;
        }
        int left = names.getFirst().key().equals(ms.getFirst()) ? 0 : 1;
        String a = Pattern.quote(names.get(left).matchedText());
        String b = Pattern.quote(names.get(1 - left).matchedText());
        String phrase =
                "(?iu)%s\\s*%s\\s*%s".formatted(a, QUERY.rx("binary.pair"), b)
                        + "的?比率|(?iu)%s\\s*%s\\s*%s"
                                .formatted(a, QUERY.except("zh", "und").rx("binary.divide"), b);
        var m = Pattern.compile(phrase).matcher(text);
        if (!m.find() || text.substring(0, m.start()).matches("(?s).*[+×*/÷－-]\\s*")) {
            return false;
        }
        String tail = text.substring(m.end()).replaceFirst("[？?。]$", "").strip();
        return tail.isEmpty() || NumericComparison.expression(false).matcher(tail).matches();
    }
}

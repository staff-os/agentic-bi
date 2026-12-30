package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 将原句中必须保留的约束与实际计划再配对。普通问数、确认选择和完整查询编辑共用。 */
public final class QueryRequirements {
    private static final Vocabulary LEXICON = Vocabulary.of("requirements");

    private static final Pattern COMPARISON = NumericComparison.expression(false);
    private static final Pattern AGGREGATE =
            Pattern.compile(LEXICON.expand("{{sum.action}}|{{scope.aggregate}}"));

    private static final String NUM = "(?:[0-9]{1,3}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    private static final Pattern TAIL =
            Pattern.compile("(上个?月|本月|这个月|" + NUM + "月份?)的?(?:最后|末尾|末)(?:的)?(" + NUM + ")[天日]");
    private static final Pattern RANK =
            Pattern.compile(
                    "(?:前|后|倒数|最[高低多少长短]的?|哪)("
                            + NUM
                            + LEXICON.expand(")(?:{{rank.counter}})(?!月|周|星期|工作日|百分点)"));
    private static final Pattern LIMIT_ONE =
            Pattern.compile(
                    LEXICON.expand(
                            "(?:只(?:{{rank.verb}})?第[一1]名|第[一1]名[。?？]?$|哪个|哪家|哪位|哪座|哪一[个家类种处位])"));
    private static final Pattern PRESENCE =
            Pattern.compile(
                    LEXICON.expand(
                            "({{availability.filled}}|未填写?|没填写?|没有填写?|有填写?|没有登记|未登记|为空|缺失|空白|(?:{{availability.operator}})(?:零|0))(?![0-9.%％])"));
    private static final Pattern RANGE_TAIL =
            Pattern.compile(
                    "^([\\p{IsHan}a-zA-Z%]{0,7}?)(?:到|至|~|～)(-?[0-9]{1,12}(?:\\.[0-9]{1,6})?)(?![0-9.])");
    private static final Pattern TYPED_WORD =
            Pattern.compile(
                    LEXICON.expand(
                            "(?:换算|折算|折成|换成|折合|按.+?计价|{{conversion.marker}}|[0-9一二两三四五六七八九十]+(?:{{quantity.counter}})|(?:多少|几)(?:{{quantity.unit}}))"));
    private static final Pattern PAIR =
            Pattern.compile("[^，,的]{1,26}的[^，,的]{1,26}(?:或者|以及|或|和|与|、)[^，,的]{1,26}的[^，,的]{1,26}");
    private static final Pattern INTERNAL =
            Pattern.compile(
                    LEXICON.expand(
                            "占(?:到|了)?(?:该|本|每个?|各个?|同一|所在|本组|组内).{0,24}(?:{{share.scope}})"));
    private static final Pattern QUALIFIED =
            Pattern.compile(
                    LEXICON.expand(
                            "{{filter.qualifier}}|.{1,16}[前后].+的|(?:由于|因).{1,24}(?:引起|引发|造成|导致)"));
    private static final Pattern MARKER =
            Pattern.compile(
                    LEXICON.expand("(?:{{condition.prefix}}|从[大小高低多少快慢]到|前")
                            + NUM
                            + LEXICON.expand("|{{condition.operator}}|[<>≤≥])"));

    private QueryRequirements() {}

    public static @Nullable String problem(String message, SemanticQuery q, SemanticModel model) {
        return problem(message, q, model, null);
    }

    public static @Nullable String problem(
            String message, SemanticQuery q, SemanticModel model, @Nullable LocalDate today) {
        String text = message.replaceAll("\\s+", "");
        if (text.length() > 512) {
            return "请将要求拆成更短的步骤，以便逐项核对计算条件。";
        }
        if (FilterConflict.impossible(q.filters()) || FilterConflict.impossible(q.having())) {
            return FilterConflict.HINT;
        }
        if (q.having() != null
                && !q.dimensions().isEmpty()
                && Vocabulary.of("conditions").pattern("group.anchor").matcher(text).find()
                && !AGGREGATE.matcher(text).find()) {
            var clause = COMPARISON.matcher(text);
            while (clause.find()) {
                if (text.substring(clause.end()).matches("的[。?？]?")) {
                    return "请说明条件针对每条记录，还是针对分组后的汇总值。";
                }
            }
        }
        if (UnitRateRequirement.missing(message, q, model)) {
            return "请确认每单位的分母字段、计量单位和计算方式，不能用总量代替单位值。";
        }
        if (aggregationConflict(text, q, model)) {
            return "请确认汇总方式与去重依据。单价、均值或快照不能当作可加总量，独立对象需要已核实的标识。";
        }
        if (MemberRequirements.conflicts(text, q, model)) {
            return ClarificationDetails.count(text);
        }
        if (timeLost(text, q, today)) {
            return "请确认日期范围和天数，不能把部分日期当作排名条数。";
        }
        if (limitLost(text, q)) {
            return "请确认排名的数量与方向，或说明是否需要全部结果。";
        }
        if (groupLost(text, q, model)) {
            return "请确认需要同时保留的分组维度，不能将分组结果改为总计。";
        }
        if (pairLost(text, q, model)) {
            return "请确认条件怎样配对，不能将各组成员分别合并。";
        }
        if (shareLost(text, q)) {
            return "请确认各组内分子的条件与分母范围，不能改成各组占总体的份额。";
        }
        if (presenceLost(text, q, model)) {
            return "请确认要筛选的原始字段和条件。缺失、非空和数值零需要分开处理。";
        }
        String incomplete = entityCut(text, q, model);
        if (incomplete != null) {
            return "请确认完整的筛选值「" + incomplete + "」和所属字段，无法只使用名称的一部分。";
        }
        return null;
    }

    private static boolean aggregationConflict(
            String text, SemanticQuery query, SemanticModel model) {
        boolean distinct = text.matches(".*(?:去重|不重复|(?:同一|相同).{1,12}只(?:计|算|数)(?:一|1)次).*");
        boolean sum =
                text.matches(LEXICON.expand(".*(?:{{sum.action}}).*"))
                        && !text.matches(
                                LEXICON.expand(".*(?:{{ratio.operation}}|每.+(?:分摊|平摊)).*"));
        if (!distinct && !sum) {
            return false;
        }
        boolean hasIdentity = false;
        for (var ref : query.metrics()) {
            var metric = model.metric(ref.metric()).orElse(null);
            if (metric == null || metric.defaultCaliber() == null) {
                continue;
            }
            var caliber = model.caliber(metric.defaultCaliber()).orElse(null);
            if (caliber == null) {
                continue;
            }
            var agg = caliber.aggregation();
            if (agg == null) {
                continue;
            }
            if (agg.fn() == io.staffos.semantic.model.Enums.AggFunction.COUNT_DISTINCT) {
                hasIdentity = true;
            }
            var projection = ref.projection();
            if (sum
                    && projection == null
                    && agg.fn() == io.staffos.semantic.model.Enums.AggFunction.AVG) {
                return true;
            }
        }
        return distinct && !hasIdentity;
    }

    public static boolean wouldDrop(String question, String suggestion) {
        if (question.length() > 512) {
            return true;
        }
        // 未解析的条件可能夹在两个已识别词之间。仅保留连接词，不能证明两个操作数都被保留。
        if ((QUALIFIED.matcher(question).find() || scoped(question))
                && suggestion.length() <= question.length()
                && !compact(suggestion).contains(compact(question))) {
            return true;
        }
        return loses(MARKER, question, suggestion) || loses(TYPED_WORD, question, suggestion);
    }

    private static boolean scoped(String text) {
        return text.matches(
                LEXICON.expand(
                                ".*(?:在.{1,28}(?:上|内|中|的)|按照?.{1,28}(?:{{group.action}})|按.{1,16}(?:姓名|编号|身份|名称)|(?:每|各).{1,16}分别|[，、和与].{1,24}这")
                        + SpokenMembers.NUMBER
                        + SpokenMembers.CLASSIFIER
                        + ").*");
    }

    private static String compact(String text) {
        return text.replaceAll("[\\s，,。？?!！]", "").replaceFirst("^(?:请问|请|帮我|查询)", "");
    }

    private static boolean loses(Pattern pattern, String question, String suggestion) {
        var match = pattern.matcher(question);
        int checked = 0;
        while (match.find()) {
            int at = suggestion.indexOf(match.group(), checked);
            if (at < 0) {
                return true;
            }
            checked = at + match.group().length();
        }
        return false;
    }

    private static boolean timeLost(String text, SemanticQuery q, @Nullable LocalDate today) {
        var match = TAIL.matcher(text);
        if (!match.find()) {
            return false;
        }
        var time = q.time();
        var range = time == null ? null : time.range();
        LocalDate end = range == null ? null : range.end();
        if (end == null || end.lengthOfMonth() != end.getDayOfMonth()) {
            return true;
        }
        String month = match.group(1).replaceFirst("月份?$", "");
        if (month.matches(NUM) && TimePhrases.number(month) != end.getMonthValue()) {
            return true;
        }
        if (today != null) {
            if (month.equals("上") || month.equals("上个")) {
                if (!java.time.YearMonth.from(end)
                        .equals(java.time.YearMonth.from(today.minusMonths(1)))) {
                    return true;
                }
            } else if (month.equals("本") || month.equals("这个")) {
                if (!java.time.YearMonth.from(end).equals(java.time.YearMonth.from(today))) {
                    return true;
                }
            }
        }
        var year = Pattern.compile("(20[0-9]{2})年$").matcher(text.substring(0, match.start()));
        if (year.find() && end.getYear() != Integer.parseInt(year.group(1))) {
            return true;
        }
        int days = TimePhrases.number(match.group(2));
        return days < 1
                || days > end.lengthOfMonth()
                || !end.minusDays(days - 1L).equals(range.start());
    }

    private static boolean limitLost(String text, SemanticQuery q) {
        boolean ranking = text.matches(".*(?:最[高低多少长短]|排[名单序]|第[一1]名|前" + NUM + "名|倒数|降序|升序).*");
        var inline =
                Pattern.compile(
                                LEXICON.expand(
                                        "(从|由)({{rank.direction}})(?:排)?到({{rank.direction}})"))
                        .matcher(text);
        if (inline.find()) {
            var way = inline.group(2) + inline.group(3);
            if (!way.matches(LEXICON.alternatives("rank.transition"))
                    || q.orderBy().isEmpty()
                    || q.orderBy().getFirst().desc() != LEXICON.is("rank.descending", way)) {
                return true;
            }
        }
        if (!ranking) {
            return false;
        }
        if (text.matches(LEXICON.expand(".*(?:{{rank.clear}}|(?:取消|不要|去掉)排名限制).*"))
                && q.limit() != null) {
            return true;
        }
        if (text.matches(
                LEXICON.expand(".*(?:{{rank.negative}})(?:仅仅?|只)(?:{{rank.retain}})?(?:第[一1]名|前")
                        + NUM
                        + ").*")) {
            return q.limit() != null;
        }
        if (text.matches(LEXICON.expand(".*(?:{{rank.remove}}).{0,6}(?:排名|第一名|前") + NUM + ").*")) {
            return false;
        }
        if (wrongDirection(text, q)) {
            return true;
        }
        var count = RANK.matcher(text);
        if (count.find()) {
            return !Objects.equals(q.limit(), TimePhrases.number(count.group(1)))
                    || q.orderBy().isEmpty();
        }
        if (LIMIT_ONE.matcher(text).find()
                && !text.matches(LEXICON.expand(".*哪一?个(?:{{time.unit}}).*"))
                && !changeRank(text, q)
                && !text.contains("前")
                && !text.matches(LEXICON.expand(".*(?:{{rank.selection}}).*"))) {
            return !Objects.equals(q.limit(), 1) || q.orderBy().isEmpty();
        }
        return false;
    }

    private static boolean wrongDirection(String text, SemanticQuery q) {
        if (q.orderBy().isEmpty() || q.limit() == null) {
            return false;
        }
        if (changeRank(text, q)) {
            boolean fall = text.matches(LEXICON.expand(".*(?:{{change.negative}})(?:了)?最[多大].*"));
            boolean rise = text.matches(LEXICON.expand(".*(?:{{change.positive}})(?:了)?最[多大].*"));
            return fall != rise && q.orderBy().getFirst().desc() != rise;
        }
        boolean upper = text.matches(".*最[高大多长].*");
        boolean lower = text.matches(".*最[低小少短].*");
        return upper != lower && q.orderBy().getFirst().desc() != upper;
    }

    private static boolean changeRank(String text, SemanticQuery query) {
        var time = query.time();
        return time != null
                && !time.compare().isEmpty()
                && !query.orderBy().isEmpty()
                && text.matches(LEXICON.expand(".*(?:{{change.down}}).*"));
    }

    private static boolean groupLost(String text, SemanticQuery q, SemanticModel model) {
        if (!text.matches(LEXICON.expand(".*(?:{{group.request}}).*"))) {
            return false;
        }
        var wanted = new HashSet<String>();
        for (var dim : model.dimensions()) {
            String label = dim.name();
            if (label.length() < 2
                    || !text.contains(label)
                    || GroupingTerms.excluded(text, label)) {
                continue;
            }
            var quoted = Pattern.quote(label);
            if (text.matches(
                            ".*(?:每个?|各个?|按照?)"
                                    + quoted
                                    + LEXICON.expand("(?:与|和|、|{{group.link}}).*"))
                    || text.matches(
                            ".*(?:按|每|各)[^，,。]{1,18}[和与、及]"
                                    + quoted
                                    + LEXICON.expand("(?:{{group.verb}}|[，,]).*"))) {
                wanted.add(label);
            }
        }
        if (wanted.size() < 2) {
            return false;
        }
        for (var ref : q.dimensions()) {
            var dim = model.dimension(ref.dimension()).orElse(null);
            if (dim != null) {
                wanted.remove(dim.name());
                wanted.removeAll(dim.synonyms());
            }
        }
        return !wanted.isEmpty();
    }

    private static boolean pairLost(String text, SemanticQuery q, SemanticModel model) {
        var tree = q.filters();
        if (tree != null && PairedReading.crossed(text, tree, model)) {
            return true;
        }
        if (!PAIR.matcher(text).find()) {
            return false;
        }
        if (tree == null) {
            return SpokenClauses.paired(text);
        }
        var branches = tree.or();
        if (branches == null) {
            return tree.leaves().stream()
                            .filter(f ->
                                    "in".equals(f.op())
                                            && f.value() instanceof List<?> l
                                            && l.size() > 1)
                            .count()
                    >= 2;
        }
        if (branches.size() != 2) {
            return true;
        }
        for (var branch : branches) {
            var terms = branch.and();
            if (terms == null
                    || terms.size() != 2
                    || !connected(text, terms.getFirst(), terms.getLast(), model)) {
                return true;
            }
        }
        return false;
    }

    private static boolean connected(
            String text, FilterNode one, FilterNode two, SemanticModel model) {
        if (!"eq".equals(one.op())
                || !"eq".equals(two.op())
                || !(one.value() instanceof String a)
                || !(two.value() instanceof String b)) {
            return false;
        }
        var left = model.dimension(one.field()).orElse(null);
        var right = model.dimension(two.field()).orElse(null);
        if (left == null || right == null || left.equals(right)) {
            return false;
        }
        for (String value : List.of(a, left.text(a))) {
            for (String other : List.of(b, right.text(b))) {
                if (text.contains(value + "的" + other) || text.contains(other + "的" + value)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean shareLost(String text, SemanticQuery q) {
        if (!INTERNAL.matcher(text).find()
                && !SpokenScope.withinEachGroup(text)
                && !text.matches(".*(?:每|各|按)[^，,]{1,20}(?:内部|之内|组内|里面|中)[，,]?.+占比.*")) {
            return false;
        }
        return q.derived().stream().anyMatch(d -> d.expr().matches("\\s*share\\s*\\(.*"));
    }

    static boolean presenceLost(String text, SemanticQuery q, SemanticModel model) {
        if (q.detailRows()
                || text.matches(LEXICON.expand(".*(?:{{empty.override}}).*"))
                || !text.matches(LEXICON.expand(".*(?:{{count.question}}).*"))) {
            return false;
        }
        var checks = PRESENCE.matcher(text);
        var filter = q.filters();
        var available = new ArrayList<>(filter == null ? List.<FilterNode>of() : filter.leaves());
        while (checks.find()) {
            var word = checks.group();
            String before = text.substring(0, checks.start());
            String after = text.substring(checks.end());
            if (before.matches(".*(?:删除|去掉|移除|清除|取消).{0,36}")
                    && after.matches("的?(?:条件|限制|筛选|要求)[。？?]?")
                    && available.stream().noneMatch(f -> comparison(f, word))) {
                continue;
            }
            if (word.equals("为0") && closedRange(q, model, before, after)) {
                continue;
            }
            if (available.stream()
                    .anyMatch(f ->
                            "eq".equals(f.op())
                                    && word.equals(f.value())
                                    && model.dimension(f.field())
                                            .filter(d ->
                                                    before.endsWith(d.name())
                                                            || before.endsWith(d.name() + "为")
                                                            || before.endsWith(d.name() + "是"))
                                            .isPresent())) {
                continue;
            }
            if (before.matches(".*(?:合计|汇总|总额|总和)$") && q.having() != null) {
                continue;
            }
            var hits =
                    available.stream()
                            .filter(f -> comparison(f, word))
                            .filter(f -> reference(q, model, f, before, after))
                            .toList();
            if (hits.isEmpty()) {
                return true;
            }
            available.remove(hits.getFirst());
        }
        return false;
    }

    /** 区间从零开始时，核实同一原始字段上的上下界，不能把它改成等于零。 */
    private static boolean closedRange(
            SemanticQuery q, SemanticModel model, String before, String after) {
        var tail = RANGE_TAIL.matcher(after);
        var filter = q.filters();
        var conditions = filter == null ? null : filter.and();
        if (!tail.find() || conditions == null) {
            return false;
        }
        var high = new BigDecimal(tail.group(2));
        for (var lower : conditions) {
            if (!"gte".equals(lower.op())
                    || !(lower.value() instanceof Number n)
                    || new BigDecimal(n.toString()).signum() != 0
                    || !reference(q, model, lower, before, after)) {
                continue;
            }
            return conditions.stream()
                    .anyMatch(upper ->
                            "lte".equals(upper.op())
                                    && Objects.equals(lower.field(), upper.field())
                                    && upper.value() instanceof Number x
                                    && high.compareTo(new BigDecimal(x.toString())) == 0);
        }
        return false;
    }

    private static boolean comparison(FilterNode f, String word) {
        if (word.endsWith("零") || word.endsWith("0")) {
            var op = word.startsWith("不") ? "ne" : "eq";
            return op.equals(f.op())
                    && f.value() instanceof Number x
                    && new BigDecimal(x.toString()).signum() == 0;
        }
        boolean missing = !word.matches(LEXICON.expand("{{availability.recorded}}|有填写?"));
        return "is_null".equals(f.op()) && Objects.equals(f.value(), missing);
    }

    private static boolean reference(
            SemanticQuery q, SemanticModel model, FilterNode leaf, String before, String after) {
        var sources =
                q.metrics().stream()
                        .flatMap(m -> model.datasetsOf(m.metric()).stream())
                        .distinct()
                        .toList();
        if (sources.size() != 1) {
            return false;
        }
        var ds = model.dataset(sources.getFirst()).orElse(null);
        if (ds == null) {
            return false;
        }
        var field = ds.field(leaf.field()).orElse(null);
        if (field == null || field.calculated()) {
            return false;
        }
        if (before.matches(LEXICON.expand(".*(?:{{edit.action}})$"))
                && after.matches("(?:的|的记录)?[。？?]?$")) {
            return true;
        }
        String description = Objects.toString(field.description(), "");
        for (String name : description.split("[：:]")) {
            var simple = name.replaceFirst("(?:[（(【][^）)】]{1,10}[）)】]|[_ ]\\S{1,8})$", "");
            if (simple.length() >= 2
                    && (before.endsWith(simple)
                            || after.startsWith(simple)
                            || before.endsWith(name)
                            || after.startsWith(name))) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable String entityCut(String text, SemanticQuery q, SemanticModel model) {
        var tree = q.filters();
        if (tree == null) {
            return null;
        }
        for (var leaf : tree.leaves()) {
            if (!Set.of("in", "eq", "ne", "not_in").contains(Objects.toString(leaf.op(), ""))) {
                continue;
            }
            var dim = model.dimension(leaf.field()).orElse(null);
            if (dim == null) {
                continue;
            }
            if (("ne".equals(leaf.op()) || "not_in".equals(leaf.op())) && text.contains("非")) {
                continue;
            }
            var value = leaf.value();
            List<?> terms =
                    value instanceof List<?> list
                            ? list
                            : java.util.Collections.singletonList(value);
            for (Object item : terms) {
                if (item instanceof String s) {
                    var term = cut(text, dim, s);
                    if (term == null && "eq".equals(leaf.op())) {
                        term = RequestedMember.longer(text, s, dim, q, model);
                    }
                    if (term != null) {
                        return term;
                    }
                }
            }
        }
        return null;
    }

    private static @Nullable String cut(String text, Dimension dim, String value) {
        if (value.length() < 2 || !text.contains(value)) {
            return null;
        }
        if (dim.values().stream()
                .anyMatch(v ->
                        v.value().equals(value)
                                && v.aliases().stream()
                                        .anyMatch(w ->
                                                w.length() > value.length() && text.contains(w)))) {
            return null;
        }
        int at = text.indexOf(value);
        if (at < 1) {
            return null;
        }
        String before = text.substring(0, at);
        var modifier = Pattern.compile(LEXICON.expand("(?:{{entity.prefix}})$")).matcher(before);
        return !before.endsWith(dim.name()) && modifier.find() ? modifier.group() + value : null;
    }
}

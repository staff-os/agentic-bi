package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 从原句、授权目录和上一轮成功结果独立抽取关键要求。影子模式不查库、不改变回复或向会话写入诊断。 */
public record QuestionCheck(
        Mode mode, Consumer<Result> observer, BiConsumer<Aspect, Status> details) {
    public QuestionCheck(Mode mode, Consumer<Result> observer) {
        this(mode, observer, (aspect, status) -> {});
    }

    /** 未提及、含义不唯一和不支持的要求都保留未覆盖，不能当成核对通过。 */
    public enum Aspect {
        PERIOD,
        TIME_ROLE,
        METRIC,
        IDENTITY,
        SCOPE,
        GROUP,
        MEMBER,
        ROW,
        HAVING,
        UNIT,
        ORDER,
        FORMULA
    }

    public enum Status {
        MATCHED,
        CONFLICT,
        UNCOVERED
    }

    /** 只保留固定类别，不持有原句、取值、查询或用户身份。 */
    public record Report(Result result, Map<Aspect, Status> items) {
        public Report {
            items = Map.copyOf(items);
        }
    }

    private static final Vocabulary LEXICON = Vocabulary.of("dialogue");

    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }

    public enum Result {
        UNCOVERED,
        CONSISTENT,
        PAIR,
        NEGATION,
        OBSERVATION,
        CONFLICT,
        MEMBER,
        DENOMINATOR,
        CONTINUATION,
        PERIOD,
        TIME_ROLE,
        METRIC,
        IDENTITY,
        GROUP,
        ROW,
        HAVING,
        ORDER,
        UNAVAILABLE
    }

    private static final Pattern OP = Pattern.compile("除以|占(?:了|到)?(?!比)|[÷／/]|是(?=.{2,24}的百分之几$)");
    private static final Pattern NEGATIVE =
            Pattern.compile(LEXICON.expand("(?:{{check.exclude}})(.{1,32})$"));
    private static final Pattern PREFIX =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:{{check.request}}|上个?月|上周|本周|本月|这个月|上个?季度|(?:最近|近|过去)[一二三四五六七八九十0-9]{1,3}(?:天|周|个?月)|(?:20[0-9]{2}年)?[0-9一二三四五六七八九十]{1,3}月(?:[0-9一二三四五六七八九十]{1,3}[日号])?){1,4}"));
    private static final Pattern DROP =
            Pattern.compile("(?:不限前[一二三四五六七八九十0-9]+名?|取消排名限制|取消前[一二三四五六七八九十0-9]+名限制)");

    public static final QuestionCheck SHADOW = new QuestionCheck(Mode.SHADOW, ignored -> {});

    /** 只记录固定原因。旁路监控失败不影响用户请求。 */
    public ParseOutcome.@Nullable Clarify verify(
            Today clock,
            String message,
            SemanticModel model,
            Scope scope,
            @Nullable SemanticQuery previous,
            SemanticQuery candidate) {
        if (mode == Mode.OFF) {
            return null;
        }
        Report report = audit(clock, message, model, scope, previous, candidate);
        var result = report.result();
        report.items()
                .forEach((aspect, status) -> {
                    try {
                        details.accept(aspect, status);
                    } catch (RuntimeException ignored) {
                        // 某一项统计失败不能改变判定，也不能影响其余项。
                    }
                });
        try {
            observer.accept(result);
        } catch (RuntimeException ignored) {
            // 保留原判定。
        }
        if (mode != Mode.ACTIVE) {
            return null;
        }
        var hint =
                switch (result) {
                    case PAIR -> "请逐组确认两项筛选条件，不能把不同组的成员交叉组合。";
                    case CONFLICT -> FilterConflict.HINT;
                    case MEMBER -> "请确认筛选值和对应维度，不能省略明确指定的取值。";
                    case NEGATION -> "请确认要排除的取值和对应维度，不能改为只保留这些值。";
                    case DENOMINATOR -> "请确认相除的两个指标，说明分子、分母及各自的统计范围。";
                    case OBSERVATION -> "请确认哪一列需要判空或比较零值，以及哪一列需要汇总。";
                    case CONTINUATION -> "无法保留上一次的条件、分组、计算或排序，请说明全部改动。";
                    case PERIOD -> "请核对统计日期、时间粒度和对比期间。";
                    case TIME_ROLE -> "请确认指标应按哪一列日期统计。";
                    case METRIC -> "请核对要统计的指标与计算方式。";
                    case IDENTITY -> "请确认计数对象和去重依据。";
                    case GROUP -> "请确认需要保留的分组维度。";
                    case ROW -> "请核对每条记录的筛选字段、比较方向、数值和单位。";
                    case HAVING -> "请核对分组汇总后的比较方向、门槛和单位。";
                    case ORDER -> "请核对排名依据、排序方向和条数。";
                    case UNAVAILABLE -> "关键要求暂时无法复核，请稍后重试。";
                    case CONSISTENT, UNCOVERED -> null;
                };
        return hint == null ? null : new ParseOutcome.Clarify(hint, "revise", message, List.of());
    }

    public ParseOutcome.@Nullable Clarify verifyTurn(
            Today clock,
            String message,
            SemanticModel model,
            Scope scope,
            Turn turn,
            ParseOutcome.Understood answer) {
        var previous = turn.previous();
        var base = previous == null || answer.followUp() == null ? null : previous.toQuery();
        return verify(clock, message, model, scope, base, answer.query());
    }

    public static Result inspect(
            Today clock,
            String message,
            SemanticModel model,
            Scope scope,
            @Nullable SemanticQuery previous,
            SemanticQuery candidate) {
        return audit(clock, message, model, scope, previous, candidate).result();
    }

    public static Report audit(
            Today clock,
            String message,
            SemanticModel model,
            Scope scope,
            @Nullable SemanticQuery previous,
            SemanticQuery candidate) {
        var items = new Items();
        try {
            if (FilterConflict.impossible(candidate.filters())) {
                items.check(Aspect.ROW, false, Result.CONFLICT);
            }
            if (FilterConflict.impossible(candidate.having())) {
                items.check(Aspect.HAVING, false, Result.CONFLICT);
            }
            if (message.length() <= 180) {
                var text = message.strip().replaceFirst("呢?[？?。]?$", "");
                if (previous != null) {
                    continuation(clock, text, previous, candidate, items);
                } else {
                    initial(clock, text, model.forTenant(scope.tenant()), scope, candidate, items);
                }
            }
            return items.report();
        } catch (RuntimeException unavailable) {
            return new Items().unavailable();
        }
    }

    /** 同一项有多条证据时保留冲突。对外沿用首个冲突提示，观察时同时记录其余项。 */
    static final class Items {
        private final EnumMap<Aspect, Status> items = new EnumMap<>(Aspect.class);
        private Result result = Result.UNCOVERED;

        Items() {
            for (var aspect : Aspect.values()) {
                items.put(aspect, Status.UNCOVERED);
            }
        }

        void check(Aspect aspect, boolean matched, Result conflict) {
            if (items.get(aspect) != Status.CONFLICT) {
                items.put(aspect, matched ? Status.MATCHED : Status.CONFLICT);
            }
            if (result == Result.UNCOVERED || result == Result.CONSISTENT) {
                result = matched ? Result.CONSISTENT : conflict;
            }
        }

        Report report() {
            return new Report(result, items);
        }

        Report unavailable() {
            return new Report(Result.UNAVAILABLE, items);
        }
    }

    private static void initial(
            Today clock,
            String text,
            SemanticModel model,
            Scope scope,
            SemanticQuery candidate,
            Items items) {
        if (QueryRequirements.presenceLost(text, candidate, model)) {
            items.check(Aspect.ROW, false, Result.OBSERVATION);
        }
        var mentioned = conditions(text, model, scope);
        if (mentioned != null) {
            var alternatives = mentioned.or();
            var reason =
                    alternatives != null && !alternatives.getFirst().isLeaf()
                            ? Result.PAIR
                            : mentioned.leaves().stream().anyMatch(f -> "ne".equals(f.op()))
                                    ? Result.NEGATION
                                    : Result.MEMBER;
            items.check(Aspect.MEMBER, requires(mentioned, candidate.filters()), reason);
        }
        var division = division(text, model, scope);
        if (division != null) {
            items.check(
                    Aspect.FORMULA, division.matches(candidate, model, scope), Result.DENOMINATOR);
        }
        var source = QuestionEvidence.read(text, model, scope, clock);
        if (source != null) {
            source.compare(clock, model, scope, candidate, items);
        }
    }

    private static void continuation(
            Today clock, String text, SemanticQuery base, SemanticQuery candidate, Items items) {
        var words = text.split("[，,；;]", -1);
        if (words.length > 2
                || !EditPeriod.command(words[0])
                || words.length == 2 && !DROP.matcher(words[1]).matches()) {
            return;
        }
        items.check(Aspect.METRIC, base.metrics().equals(candidate.metrics()), Result.CONTINUATION);
        if (!base.derived().isEmpty() || !candidate.derived().isEmpty()) {
            items.check(
                    Aspect.FORMULA,
                    base.derived().equals(candidate.derived()),
                    Result.CONTINUATION);
        }
        if (!base.dimensions().isEmpty() || !candidate.dimensions().isEmpty()) {
            items.check(
                    Aspect.GROUP,
                    base.dimensions().equals(candidate.dimensions()),
                    Result.CONTINUATION);
        }
        if (base.filters() != null || candidate.filters() != null) {
            items.check(Aspect.ROW, same(base.filters(), candidate.filters()), Result.CONTINUATION);
        }
        if (base.having() != null || candidate.having() != null) {
            items.check(
                    Aspect.HAVING,
                    sameThresholds(base.having(), candidate.having(), base, candidate),
                    Result.CONTINUATION);
        }
        items.check(
                Aspect.SCOPE,
                Objects.equals(base.dataset(), candidate.dataset())
                        && base.effectiveOptions().equals(candidate.effectiveOptions()),
                Result.CONTINUATION);
        if (ordered(base) || ordered(candidate)) {
            items.check(
                    Aspect.ORDER,
                    sameOrder(base, candidate)
                            && Objects.equals(
                                    words.length == 2 ? null : base.limit(), candidate.limit()),
                    Result.CONTINUATION);
        }
        if (field(base) != null || field(candidate) != null) {
            items.check(
                    Aspect.TIME_ROLE,
                    Objects.equals(field(base), field(candidate)),
                    Result.CONTINUATION);
        }
        items.check(
                Aspect.PERIOD,
                retainedTime(clock, words[0], base.time(), candidate.time()),
                Result.CONTINUATION);
    }

    private static boolean ordered(SemanticQuery query) {
        return !query.orderBy().isEmpty() || query.limit() != null;
    }

    private static @Nullable String field(SemanticQuery query) {
        var time = query.time();
        return time == null ? null : time.field();
    }

    /** 周环比改为月环比后，比较列后缀随周期变化。只对合法比较列按语义比对，保留运算符和数值。 */
    private static boolean sameThresholds(
            @Nullable FilterNode a,
            @Nullable FilterNode b,
            SemanticQuery base,
            SemanticQuery candidate) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.isLeaf() && b.isLeaf()) {
            var left = Threshold.of(a, base);
            var right = Threshold.of(b, candidate);
            if (left == null && right == null) {
                return a.equals(b);
            }
            return Objects.equals(left, right);
        }
        if (a.isLeaf() || b.isLeaf() || (a.and() == null) != (b.and() == null)) {
            return false;
        }
        var left = a.and() == null ? a.or() : a.and();
        var right = b.and() == null ? b.or() : b.and();
        if (left == null || right == null || left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            if (!sameThresholds(left.get(i), right.get(i), base, candidate)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameOrder(SemanticQuery base, SemanticQuery candidate) {
        if (base.orderBy().size() != candidate.orderBy().size()) {
            return false;
        }
        for (int i = 0; i < base.orderBy().size(); i++) {
            var a = base.orderBy().get(i);
            var b = candidate.orderBy().get(i);
            if (a.desc() != b.desc()
                    || !sameThresholds(
                            FilterNode.leaf(a.field(), "gt", 0),
                            FilterNode.leaf(b.field(), "gt", 0),
                            base,
                            candidate)) {
                return false;
            }
        }
        return true;
    }

    /** 改问期间须真实变化到指定日期，原时间角色、粒度、对照和日历条件也不能丢。 */
    private static boolean retainedTime(
            Today clock, String phrase, @Nullable TimeSpec before, @Nullable TimeSpec after) {
        var actual = after == null ? null : after.range();
        if (before == null || after == null || actual == null) {
            return false;
        }
        var day = Day.plain(clock.today());
        var range = EditPeriod.read(phrase, day);
        if (range == null
                || !range.equals(actual) && !clock.period(range).equals(clock.period(actual))) {
            return false;
        }
        var compare = EditPeriod.comparisons(range, before.compare(), day);
        return Objects.equals(before.grain(), after.grain())
                && Objects.equals(before.days(), after.days())
                && Objects.equals(before.timezone(), after.timezone())
                && Objects.equals(before.calendar(), after.calendar())
                && after.compare().equals(compare)
                && Objects.equals(range.lastYear(), actual.lastYear());
    }

    /** 核对已识别的一部分约束时，其他独立的且条件可以存在，不得在或分支里找到同名值就放行。 */
    static boolean requires(FilterNode required, @Nullable FilterNode actual) {
        if (same(required, actual)) {
            return true;
        }
        if (actual == null) {
            return false;
        }
        if (required.isLeaf() && actual.isLeaf()) {
            if (required.value() instanceof Number expected
                    && actual.value() instanceof Number supplied) {
                return Objects.equals(required.field(), actual.field())
                        && Objects.equals(required.op(), actual.op())
                        && new java.math.BigDecimal(expected.toString())
                                        .compareTo(new java.math.BigDecimal(supplied.toString()))
                                == 0;
            }
            return Objects.equals(required.field(), actual.field())
                    && ("ne".equals(required.op()) && "not_in".equals(actual.op())
                            || "eq".equals(required.op()) && "in".equals(actual.op()))
                    && List.of(required.value()).equals(actual.value());
        }
        var conjunction = actual.and();
        if (conjunction == null) {
            return false;
        }
        var terms = required.and();
        var expected = terms == null ? List.of(required) : terms;
        return expected.stream()
                .allMatch(f -> conjunction.stream().anyMatch(child -> requires(f, child)));
    }

    /** 仅在语义层内交换同一层的并列项，不允许展平配对或仅比较所有叶子。 */
    private static boolean same(@Nullable FilterNode left, @Nullable FilterNode right) {
        if (Objects.equals(left, right)) {
            return true;
        }
        if (left == null
                || right == null
                || left.isLeaf()
                || right.isLeaf()
                || (left.and() == null) != (right.and() == null)) {
            return false;
        }
        var a = left.and() == null ? left.or() : left.and();
        var b = right.and() == null ? right.or() : right.and();
        if (a == null || b == null || a.size() != b.size() || a.size() != 2) {
            return false;
        }
        return same(a.getFirst(), b.getFirst()) && same(a.getLast(), b.getLast())
                || same(a.getFirst(), b.getLast()) && same(a.getLast(), b.getFirst());
    }

    private static @Nullable FilterNode conditions(String text, SemanticModel model, Scope scope) {
        if (!text.matches(LEXICON.expand(".*(?:{{check.condition}}|=|和|与|或|以及|、).*"))) {
            return null;
        }
        var first = PREFIX.matcher(text).replaceFirst("").replaceFirst("^[，,]", "");
        var parts = NamedConditions.joinClauses(first).split("[，,；;]", 2);
        if (parts.length == 1) {
            int split = first.lastIndexOf('的');
            if (split <= 0) {
                return null;
            }
            var suffix = first.substring(split + 1);
            if (model.metrics().stream()
                    .noneMatch(m ->
                            suffix.startsWith(m.name())
                                    && SemanticSearch.queryable(model, m, scope))) {
                return null;
            }
            parts = new String[] {first.substring(0, split), suffix};
        }
        if (parts[1].isBlank()) {
            return null;
        }
        var visible =
                model.dimensions().stream()
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .toList();
        var named = NamedConditions.read(parts[0], visible);
        if (named != null && recognized(named, model)) {
            return named;
        }
        var negative = NEGATIVE.matcher(parts[0]);
        if (!negative.matches()) {
            return PairedReading.knownPair(parts[0], visible);
        }
        String value = negative.group(1);
        var matches = visible.stream().filter(d -> d.findValue(value).isPresent()).toList();
        if (matches.size() != 1) {
            return null;
        }
        var dim = matches.getFirst();
        return FilterNode.leaf(dim.key(), "ne", dim.normalize(value));
    }

    private static boolean recognized(FilterNode tree, SemanticModel model) {
        return tree.leaves().stream()
                .allMatch(f ->
                        model.dimension(f.field())
                                .flatMap(d -> d.findValue(String.valueOf(f.value())))
                                .isPresent());
    }

    /** 分子分母必须直接挨着运算符，重名或多个运算不沿用当前计划消歧。 */
    private static @Nullable Division division(String text, SemanticModel model, Scope scope) {
        var op = OP.matcher(text);
        if (!op.find()) {
            return null;
        }
        String left = text.substring(0, op.start()).strip().replaceFirst("(?:合计|总和)$", "");
        String right = text.substring(op.end()).strip();
        if (op.find() || right.startsWith("全部") || right.startsWith("所有")) {
            return null;
        }
        var above = new ArrayList<Metric>();
        var below = new ArrayList<Metric>();
        for (Metric m : model.metrics()) {
            if (m.name().length() < 2 || !SemanticSearch.queryable(model, m, scope)) {
                continue;
            }
            if (left.endsWith(m.name())) {
                above.add(m);
            }
            if (right.startsWith(m.name())) {
                below.add(m);
            }
        }
        if (above.size() != 1 || below.size() != 1 || above.equals(below)) {
            return null;
        }
        return new Division(above.getFirst().key(), below.getFirst().key());
    }

    private record Division(String left, String right) {
        boolean matches(SemanticQuery q, SemanticModel model, Scope scope) {
            var direct = Ratio.equivalent(left, right, model, scope);
            if (q.metrics().size() == 1 && direct.isPresent()) {
                return q.metrics()
                        .getFirst()
                        .equals(SemanticQuery.MetricRef.of(direct.get().key()));
            }
            if (!q.metrics()
                    .equals(
                            List.of(
                                    SemanticQuery.MetricRef.of(left),
                                    SemanticQuery.MetricRef.of(right)))) {
                return false;
            }
            String formula = "ratio(" + left + "," + right + ")";
            return q.derived().stream()
                    .anyMatch(d -> formula.equals(d.expr().replaceAll("\\s+", "")));
        }
    }
}

package io.staffos.agent;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QueryRequirements;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.SourceSubject;
import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.agent.nlq.TableIntent;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.nlq.Unclear;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 没有限定数据集、原解析又需要反问时，看问题说的是哪一份数据。
 *
 * <p>把每份数据单独当作限定范围，用同一套规则解析，再按提问人的权限试编译，不取数。全目录里认出的每个词，在选中的数据里也要认得，否则就是漏掉了条件。
 */
public final class DatasetPicker {
    private static final Vocabulary LEXICON = Vocabulary.of("dialogue");

    /** 解析预算和界面可显示的数量相互独立。未完成所有候选的核对时不自动选用。 */
    private static final int MAX_SOURCES = 18;

    private static final long BUDGET_NANOS = java.time.Duration.ofSeconds(5).toNanos();

    private static final int MAX_OPTIONS = 6;
    private static final int MAX_LENGTH = 300;
    private static final int LONGEST = 8;

    /** 只说明这是一份数据，不能用来区分是哪一份。 */
    private static final Pattern GENERIC = Pattern.compile(LEXICON.alternatives("data.storage"));

    private static final Pattern COUNTED =
            Pattern.compile("\\s*的?\\s*(?:笔数|单数|条数|个数|总数|数量?|有?多少|有?几|[?？]|$)");

    /** 「没有退货的」「退货以外的」说的是另一批记录，不能当作数据来源去掉。 */
    private static final Pattern NEGATED =
            Pattern.compile("(?:没有?|未|不|非|无|别|除了?|去掉|剔除|排除)\\p{IsHan}?$");

    /** 直接修饰数据名称的单字。 */
    private static final Pattern QUALIFIER = Pattern.compile("[新老旧大小男女首高低好坏真假总分]$");

    private static final Pattern GROUPED =
            Pattern.compile("(?:各|每|哪|不同|按照?|分)(?:一?[个种类些]|种类|类型)?的?$");

    private static final Pattern EXCEPT = Pattern.compile("(?:的|数据|部分)?(?:以外|之外|除外|不算|不要)");

    private static final Pattern HOW_MANY = Pattern.compile("(?:多少|几)\\p{IsHan}?$");

    private final RuleBasedQuestionParser rules;
    private final QueryService queries;

    public DatasetPicker(QueryService queries) {
        this.queries = queries;
        this.rules = new RuleBasedQuestionParser(queries);
    }

    public enum Status {
        /** 只有一份数据能完整回答，并且最符合问题。 */
        PICKED,
        /** 几份数据都能回答，请用户选择。 */
        SEVERAL,
        /** 候选过多或超出本轮预算，不能证明唯一。 */
        INCOMPLETE,
        /** 没有数据能完整回答，或者最符合的那份回答不了。 */
        NONE
    }

    /**
     * 一份数据和用它回答的结果。
     *
     * @param score 问题里有多少个字能在这份数据里找到依据
     * @param answer 完整的回答方式，回答不了时为空
     */
    public record Candidate(
            String key, String name, int score, ParseOutcome.@Nullable Understood answer) {}

    /**
     * 选择结果。
     *
     * @param candidates 试过的数据，最符合的在前
     */
    public record Decision(Status status, List<Candidate> candidates) {
        public Decision {
            candidates = List.copyOf(candidates);
        }

        private static final Decision NOTHING = new Decision(Status.NONE, List.of());

        /** 能回答的数据。 */
        public List<Candidate> able() {
            return candidates.stream().filter(c -> c.answer() != null).toList();
        }
    }

    /** 单说业务渠道时，它既可能是来源，也可能要求分组，需明确而非默认拆分。 */
    private boolean sourceOrGroup(String question, ParseOutcome parsed, SemanticModel model) {
        if (!(parsed instanceof ParseOutcome.Understood u) || u.frame().dimensions().size() != 1) {
            return false;
        }
        var name =
                model.dimension(u.frame().dimensions().getFirst())
                        .map(d -> d.name().replaceFirst("名称$", ""))
                        .orElse("");
        if (name.length() < 2
                || !question.matches("(?:上个?月|上周|昨天)" + Pattern.quote(name) + "的[^，,]+")) {
            return false;
        }
        return u.frame().metrics().stream()
                .flatMap(key -> model.datasetsOf(key).stream())
                .anyMatch(
                        k -> model.dataset(k).filter(ds -> ds.name().startsWith(name)).isPresent());
    }

    /** 明确询问受限业务域的指标时统一拒绝，不展示候选、域或字段。 */
    static void requireAccess(
            ParseOutcome result,
            String text,
            SemanticModel model,
            Scope scope,
            Turn turn,
            List<String> datasets) {
        if (!(result instanceof ParseOutcome.Clarify)
                || !datasets.isEmpty()
                || turn.previous() != null
                || turn.choice() != null) {
            return;
        }
        // 只有明确指定分组和指标，且两者同属不可见域时才拒绝。孤立名称可能仍需消歧。
        var parts =
                Pattern.compile(
                                "^(?:昨天|今天|上周|上个?月)?(?:各|每个)([^的]{1,12})的(.{2,32}?)(?:还有|有|是|一共)?多少[？?]?$")
                        .matcher(text);
        if (!parts.matches()) {
            return;
        }
        var own = model.forTenant(scope.tenant());
        String target = parts.group(2);
        String group = parts.group(1);
        var matches =
                own.metrics().stream()
                        .filter(m -> m.name().equals(target) || m.synonyms().contains(target))
                        .toList();
        var dims =
                own.dimensions().stream()
                        .filter(d -> d.name().equals(group) || d.synonyms().contains(group))
                        .toList();
        if (!matches.isEmpty()
                && !dims.isEmpty()
                && matches.stream()
                        .allMatch(m ->
                                !SemanticSearch.visible(own, m.domain(), scope)
                                        && own.datasetsOf(m.key()).stream()
                                                .map(own::dataset)
                                                .flatMap(java.util.Optional::stream)
                                                .anyMatch(ds ->
                                                        dims.stream()
                                                                .anyMatch(d ->
                                                                        d.domain()
                                                                                        .equals(
                                                                                                m
                                                                                                        .domain())
                                                                                && ds.fieldForDimension(
                                                                                                d
                                                                                                        .key())
                                                                                        .isPresent())))) {
            throw new BiException(io.staffos.common.ErrorCode.PERMISSION_DENIED, "当前权限无法回答该请求。");
        }
    }

    /** 纯泛称缺少业务对象时不推荐某一个具体金额指标。 */
    ParseOutcome ambiguousMeasure(
            ParseOutcome parsed,
            List<String> datasets,
            Turn turn,
            String message,
            SemanticModel model) {
        if (turn.previous() == null
                && turn.choice() == null
                && sourceOrGroup(message, parsed, model)) {
            return new ParseOutcome.Clarify("请确认要看数据集合计还是按该维度分别统计。", "append", message, List.of());
        }
        if (parsed instanceof ParseOutcome.Clarify
                && datasets.isEmpty()
                && turn.previous() == null
                && turn.choice() == null
                && message.matches("(?:昨天|上周|上个?月)?(?:一共)?(?:金额|有多少条记录)(?:一共)?(?:多少)?[？?]?")) {
            return new ParseOutcome.Clarify("请先指定数据集和统计口径。", "append", message, List.of());
        }
        return parsed;
    }

    /** 明确的升降序约束须进入查询，即使未要求限制返回条数。 */
    static ParseOutcome.Understood ordered(String text, ParseOutcome.Understood parsed) {
        var q = parsed.query();
        Boolean ascending = SpokenOrder.direction(text);
        if (ascending == null
                || !q.orderBy().isEmpty()
                || q.dimensions().isEmpty()
                || q.metrics().size() != 1
                || !q.derived().isEmpty()
                || q.detailRows()) {
            return parsed;
        }
        boolean desc = !ascending;
        var col = q.metrics().getFirst();
        String key =
                col.projection() == null
                        ? col.metric()
                        : io.staffos.query.protocol.SemanticQuery.Projection.COLUMN;
        var order = new io.staffos.query.protocol.SemanticQuery.OrderBy(key, desc);
        var sorted =
                new io.staffos.query.protocol.SemanticQuery(
                        q.version(),
                        q.dataset(),
                        q.metrics(),
                        q.derived(),
                        q.dimensions(),
                        q.filters(),
                        q.having(),
                        q.time(),
                        List.of(order),
                        q.limit(),
                        q.options());
        return new ParseOutcome.Understood(
                sorted,
                parsed.frame().sortedByValue(ascending),
                parsed.source(),
                parsed.followUp(),
                parsed.engine());
    }

    static ParseOutcome confirmGrain(String question, ParseOutcome outcome) {
        if (outcome instanceof ParseOutcome.Understood understood) {
            var frame = understood.frame();
            if (frame.dimensions().stream().anyMatch(frame.excluded()::containsKey)
                    && question.matches(".*(?:各|每个|每家).*(?:合计|总计|总和|汇总|加起来).*")
                    && !question.matches(".*(?:分别|逐个|各自|分组|逐一).*")) {
                return new ParseOutcome.Clarify(
                        "排除指定取值后，是把其余数据合计为一个总数，还是按剩余各项分别统计？请在原问题中明确汇总范围。",
                        "append",
                        question,
                        List.of());
            }
        }
        return outcome;
    }

    public Decision decide(String question, SemanticModel model, Scope scope) {
        if (question.length() > MAX_LENGTH) {
            return Decision.NOTHING;
        }
        long started = System.nanoTime();
        model = model.forTenant(scope.tenant());
        Words words = Words.of(model, scope);
        var sources = words.relevant(question);
        if (sources.size() > MAX_SOURCES) {
            return incomplete(sources);
        }
        List<Trial> trials = new ArrayList<>();
        for (Dataset ds : sources) {
            if (overBudget(started)) {
                return incomplete(sources);
            }
            Trial t = trial(question, ds, words, model, scope);
            if (t.score() > 0) {
                trials.add(t);
            }
        }
        trials.sort(Comparator.comparingInt(Trial::score).reversed());
        List<Candidate> candidates = new ArrayList<>();
        for (var t : trials) {
            if (overBudget(started)) {
                return incomplete(sources);
            }
            candidates.add(
                    new Candidate(t.ds().key(), t.ds().name(), t.score(), answer(t, model, scope)));
        }
        if (overBudget(started)) {
            return incomplete(sources);
        }
        if (candidates.stream().noneMatch(c -> c.answer() != null)) {
            var extra = spoken(question, model, scope, sources, started);
            if (extra != null) {
                return extra;
            }
        }
        // 所有候选先判定，再按可回答与相关性限制展示条数。
        var result = status(candidates);
        candidates.sort(Comparator.comparing(c -> c.answer() == null));
        return new Decision(result, candidates.stream().limit(MAX_OPTIONS).toList());
    }

    private static boolean overBudget(long started) {
        return Thread.currentThread().isInterrupted()
                || System.nanoTime() - started >= BUDGET_NANOS;
    }

    private static Decision incomplete(List<Dataset> sources) {
        return new Decision(
                Status.INCOMPLETE,
                sources.stream()
                        .limit(MAX_OPTIONS)
                        .map(ds -> new Candidate(ds.key(), ds.name(), 0, null))
                        .toList());
    }

    /** 仅在正常候选均不能回答时补充完整匹配的口语，不改变已有答案。 */
    private @Nullable Decision spoken(
            String question,
            SemanticModel model,
            Scope scope,
            List<Dataset> sources,
            long started) {
        var matches = new ArrayList<Candidate>();
        for (var ds : sources) {
            if (overBudget(started)) {
                return incomplete(sources);
            }
            var parsed = SpokenQuery.read(question, model, ds, scope, queries);
            if (parsed != null) {
                matches.add(new Candidate(ds.key(), ds.name(), question.length(), parsed));
            }
        }
        if (overBudget(started)) {
            return incomplete(sources);
        }
        if (matches.isEmpty()) {
            return null;
        }
        return new Decision(
                matches.size() == 1 ? Status.PICKED : Status.SEVERAL,
                matches.stream().limit(MAX_OPTIONS).toList());
    }

    private static Status status(List<Candidate> candidates) {
        List<Candidate> able = candidates.stream().filter(c -> c.answer() != null).toList();
        if (able.isEmpty()) {
            return Status.NONE;
        }
        if (able.size() > 1) {
            return Status.SEVERAL;
        }
        Candidate only = able.getFirst();
        // 另一份数据同样符合却回答不了，说明问题里还有没说清的地方，不能替用户决定。
        return candidates.stream().allMatch(c -> c == only || c.score() < only.score())
                ? Status.PICKED
                : Status.NONE;
    }

    /** 问题写明从哪份数据取数，而解析结果用的不是它，或者把数据集名称里的字当成了分组和筛选。 */
    boolean names(String question, ParseOutcome parsed, SemanticModel model, Scope scope) {
        if (parsed instanceof ParseOutcome.Understood u && u.source().startsWith("verified:")) {
            return false;
        }
        return Words.of(model, scope).datasets().stream()
                .anyMatch(ds -> ds.name().length() >= 3 && isSource(question, ds.name()));
    }

    /** 「退费申请里的课时数」说的是从哪里取数，「有多少笔退费申请」「退费申请数量」说的是数什么。 */
    private static boolean isSource(String question, String name) {
        int at = question.toLowerCase(Locale.ROOT).indexOf(name.toLowerCase(Locale.ROOT));
        return at >= 0
                && !COUNTED.matcher(question.substring(at + name.length())).lookingAt()
                && !HOW_MANY.matcher(question.substring(0, at)).find();
    }

    /** 「新读者」不等于读者。去掉「读者」后只剩一个「新」字，容易被当作没有意义的字漏掉。 */
    private static boolean qualified(String question, String word, boolean[] known) {
        int at = question.toLowerCase(Locale.ROOT).indexOf(word.toLowerCase(Locale.ROOT));
        return at > 0 && !known[at - 1] && QUALIFIER.matcher(question.substring(0, at)).find();
    }

    /** 「各类设备」说的是怎么分组，不是从哪份数据取数。 */
    private static boolean grouped(String question, String word) {
        int at = question.toLowerCase(Locale.ROOT).indexOf(word.toLowerCase(Locale.ROOT));
        return at > 0 && GROUPED.matcher(question.substring(0, at)).find();
    }

    private static boolean negated(String question, String word) {
        int at = question.toLowerCase(Locale.ROOT).indexOf(word.toLowerCase(Locale.ROOT));
        return at >= 0
                && (NEGATED.matcher(question.substring(0, at)).find()
                        || EXCEPT.matcher(question.substring(at + word.length())).lookingAt());
    }

    ParseOutcome checked(
            String message,
            ParseOutcome outcome,
            SemanticModel limited,
            Scope scope,
            Turn turn,
            boolean allowLocal) {
        if (outcome instanceof ParseOutcome.Understood read
                && ("multilingual".equals(read.source()) || "conditional".equals(read.source()))) {
            return OutputRequirements.check(
                    message, confirmGrain(message, read), limited, queries.today());
        }
        if (allowLocal && outcome instanceof ParseOutcome.Understood original) {
            var rebound = localList(message, original, limited, scope, turn);
            if (rebound != null) {
                outcome = rebound;
            }
        }
        if (outcome instanceof ParseOutcome.Understood parsed) {
            outcome = checkedScope(message, parsed, limited, scope, turn);
        } else if (outcome instanceof ParseOutcome.Clarify c) {
            return ClarificationOptions.prepare(message, c, limited, scope, turn, rules, queries);
        }
        return OutputRequirements.check(
                message, confirmGrain(message, outcome), limited, queries.today());
    }

    private ParseOutcome checkedScope(
            String text,
            ParseOutcome.Understood parsed,
            SemanticModel model,
            Scope scope,
            Turn turn) {
        var q = parsed.query();
        if (turn.previous() != null
                || turn.choice() != null
                || parsed.source().startsWith("verified:")
                || q.detailRows()
                || q.metrics().isEmpty()
                || !q.derived().isEmpty() && QueryRequirements.problem(text, q, model) == null) {
            return parsed;
        }
        var sources =
                q.metrics().stream()
                        .flatMap(m -> model.datasetsOf(m.metric()).stream())
                        .distinct()
                        .toList();
        if (sources.size() != 1) {
            return parsed;
        }
        var ds = model.dataset(sources.getFirst()).orElse(null);
        if (ds == null) {
            return parsed;
        }
        // 完整匹配的原始字段条件优先于把筛选字段当成第二个输出量的宽松解析。
        var precise = SpokenQuery.constrained(text, model, ds, scope, queries);
        if (precise == null) {
            return parsed;
        }
        var actual = precise.query();
        if (QueryRequirements.problem(text, q, model) != null) {
            return precise;
        }
        if (q.filters() == null
                && actual.filters() != null
                && q.metrics().equals(actual.metrics())
                && q.dimensions().equals(actual.dimensions())
                && q.having() == null
                && q.orderBy().isEmpty()
                && q.limit() == null) {
            return precise;
        }
        return parsed;
    }

    /** 跨目录的值与本表列名同名时，只有本表完整解析整句且未丢失任何其他取值才采用。 */
    ParseOutcome.@Nullable Understood localList(
            String message,
            ParseOutcome.Understood original,
            SemanticModel model,
            Scope scope,
            Turn turn) {
        var q = original.query();
        if (skipRebinding(turn, original)) {
            return null;
        }
        var sources = model.datasetsOf(q.metrics().getFirst().metric());
        if (sources.size() != 1
                || DatasetLimits.unboundDimension(original, model, sources) == null) {
            return null;
        }
        var ds = model.dataset(sources.getFirst()).orElse(null);
        if (ds == null) {
            return null;
        }
        var candidates =
                model.dimensions().stream()
                        .filter(d ->
                                ds.fieldForDimension(d.key()).isPresent()
                                        && SemanticSearch.visible(model, d.domain(), scope)
                                        && io.staffos.agent.nlq.MemberRequirements.declares(
                                                message, d.name()))
                        .toList();
        if (candidates.size() != 1) {
            return null;
        }
        var dimension = candidates.getFirst();
        var reading = SpokenQuery.read(message, model, ds, scope, queries);
        if (reading == null || !reading.query().metrics().equals(q.metrics())) {
            return null;
        }
        var filter = reading.query().filters();
        if (filter == null
                || !"in".equals(filter.op())
                || !dimension.key().equals(filter.field())
                || !(filter.value() instanceof List<?> values)) {
            return null;
        }
        return sameMembers(q.filters(), dimension, values) ? reading : null;
    }

    // 只能去掉把本地列名当成外部枚举值的条件。新解析必须保留全部其他成员。
    private static boolean sameMembers(
            io.staffos.query.protocol.@Nullable FilterNode originalFilter,
            io.staffos.semantic.model.Dimension dimension,
            List<?> values) {
        if (originalFilter == null) {
            return false;
        }
        for (var leaf : originalFilter.leaves()) {
            if (!"eq".equals(leaf.op()) && !"in".equals(leaf.op())) {
                return false;
            }
            var raw = leaf.value();
            if (raw == null) {
                return false;
            }
            var prior = raw instanceof List<?> list ? list : List.of(raw);
            if (dimension.key().equals(leaf.field())
                    ? !values.containsAll(prior)
                    : !prior.equals(List.of(dimension.name()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean skipRebinding(Turn turn, ParseOutcome.Understood original) {
        var q = original.query();
        var filter = q.filters();
        if (filter == null || filter.or() != null) {
            return true;
        }
        var clauses = filter.and();
        return (turn.previous() != null
                || turn.choice() != null
                || original.source().startsWith("verified:")
                || q.metrics().size() != 1
                || !q.dimensions().isEmpty()
                || clauses != null && clauses.stream().anyMatch(x -> !x.isLeaf())
                || q.detailRows()
                || !q.derived().isEmpty()
                || q.having() != null
                || q.limit() != null
                || !q.orderBy().isEmpty());
    }

    /**
     * 只限定了一份数据时，「上月退货的数量」里的「退货」说的就是这份数据，不是没读懂的条件。
     *
     * @param outcome 按限定范围直接解析的结果
     */
    ParseOutcome pinned(
            String message,
            ParseOutcome outcome,
            SemanticModel model,
            Scope scope,
            Turn turn,
            List<String> datasets) {
        if (datasets.size() != 1 || turn.previous() != null || turn.choice() != null) {
            return outcome;
        }
        if (outcome instanceof ParseOutcome.Clarify c && "value".equals(c.kind())) {
            return c;
        }
        SemanticModel limited = DatasetLimits.limitTo(model, datasets);
        if (outcome instanceof ParseOutcome.Understood
                && !names(message, outcome, limited, scope)) {
            return outcome;
        }
        ParseOutcome.Understood within = within(message, datasets.getFirst(), model, scope);
        if (within != null
                && TableIntent.check(message, limited, scope, turn, datasets, within)
                        instanceof ParseOutcome.Understood accepted) {
            return accepted;
        }
        if (within == null && outcome instanceof ParseOutcome.Clarify) {
            var ds = limited.dataset(datasets.getFirst()).orElse(null);
            if (ds != null) {
                var spoken = SpokenQuery.read(message, limited, ds, scope, queries);
                if (spoken != null) {
                    return spoken;
                }
            }
        }
        return within != null && outcome instanceof ParseOutcome.Clarify
                ? io.staffos.agent.nlq.CountRequest.groupedCount(
                        message, limited, scope, datasets.getFirst(), queries, outcome)
                : outcome;
    }

    /** 单表识别自己为什么答不了，供评测归类。能回答，或这份数据不走单表识别时返回 null。 */
    public static @Nullable Unclear why(
            String question, String dataset, SemanticModel model, Scope scope) {
        var ruled = new ParseOutcome.Clarify("", "append", question, List.of());
        return TableIntent.check(
                                question,
                                DatasetLimits.limitTo(model, List.of(dataset)),
                                scope,
                                Turn.NEW,
                                List.of(dataset),
                                ruled)
                        instanceof ParseOutcome.Clarify c
                ? c.reason()
                : null;
    }

    /** 用指定的数据回答；回答不了时返回 null。 */
    public ParseOutcome.@Nullable Understood within(
            String question, String dataset, SemanticModel model, Scope scope) {
        Words words = Words.of(model, scope);
        return words.datasets().stream()
                .filter(ds -> ds.key().equals(dataset))
                .findFirst()
                .map(ds -> answer(trial(question, ds, words, model, scope), model, scope))
                .orElse(null);
    }

    /**
     * 对一份数据的尝试。
     *
     * @param question 去掉了取数来源的问题
     * @param text 又去掉了只出现在这份数据名称里的说法
     * @param limited 只含这份数据的目录
     * @param negated 问题排除了这份数据，不能用它回答
     */
    private record Trial(
            Dataset ds,
            String question,
            String text,
            SemanticModel limited,
            int score,
            boolean negated) {}

    private static Trial trial(
            String question, Dataset ds, Words words, SemanticModel model, Scope scope) {
        SemanticModel limited = DatasetLimits.limitTo(model, List.of(ds.key()));
        var search = new SemanticSearch();
        boolean[] covered = new boolean[question.length()];
        String lower = question.toLowerCase(Locale.ROOT);
        String text = question;
        int score = 0;
        int named = lower.indexOf(ds.name().toLowerCase(Locale.ROOT));
        if (named >= 0) {
            score += ds.name().length();
            cover(covered, named, named + ds.name().length());
            if (isSource(question, ds.name())) {
                text = without(question, ds.name());
            }
        }
        String base = text;
        boolean[] known = new boolean[question.length()];
        for (var h : search.mentions(limited, text, scope)) {
            String said = h.matchedText().toLowerCase(Locale.ROOT);
            for (int i = lower.indexOf(said); i >= 0; i = lower.indexOf(said, i + said.length())) {
                cover(known, i, i + said.length());
            }
        }
        for (int i = 0; i < known.length; i++) {
            if (known[i] && !covered[i]) {
                covered[i] = true;
                score++;
            }
        }
        boolean negated = named >= 0 && negated(question, ds.name());
        boolean[] before = known.clone();
        for (String own : words.own(ds.key(), lower, covered)) {
            score += own.length();
            negated |= negated(question, own) || qualified(question, own, before);
            // 「解决了多少通电话」「一共多少分钟」里的词出自字段或指标，去掉就漏了条件，只能去掉数据集名称里的说法。
            if (ds.name().toLowerCase(Locale.ROOT).contains(own) && !grouped(question, own)) {
                text = without(text, own);
            }
        }
        return new Trial(ds, base, text, limited, score, negated);
    }

    private static void cover(boolean[] covered, int from, int to) {
        java.util.Arrays.fill(covered, from, to, true);
    }

    /** 「从上课记录看」「退费申请里的」整体去掉，不留下半句话。 */
    private static String without(String text, String word) {
        return Pattern.compile(
                        "(?:从|在|用|按照?|根据)?" + Pattern.quote(word) + "(?:里面?|中)?(?:来?看)?的?",
                        Pattern.CASE_INSENSITIVE)
                .matcher(text)
                .replaceFirst("");
    }

    private ParseOutcome.@Nullable Understood answer(Trial t, SemanticModel model, Scope scope) {
        if (t.negated()) {
            return null;
        }
        // 只有这份数据才用的说法也可能是计数的对象，先保留它来理解。
        var said = answer(t.question(), t, model, scope);
        return said != null || t.text().equals(t.question())
                ? said
                : answer(t.text(), t, model, scope);
    }

    private ParseOutcome.@Nullable Understood answer(
            String text, Trial t, SemanticModel model, Scope scope) {
        try {
            if (!(rules.parse(text, t.limited(), scope, Turn.NEW)
                            instanceof ParseOutcome.Understood u)
                    || u.source().startsWith("verified:")
                    || !complete(text, t.limited(), model, scope)) {
                return null;
            }
            if (sourceOrGroup(t.question(), u, t.limited())) {
                return null;
            }
            queries.compile(u.query(), t.limited(), scope);
            return u;
        } catch (BiException e) {
            return null;
        }
    }

    /** 全目录里认得的词，这份数据也都认得。 */
    private static boolean complete(
            String text, SemanticModel limited, SemanticModel model, Scope scope) {
        var search = new SemanticSearch();
        List<String> known =
                search.mentions(limited, text, scope).stream()
                        .map(h -> h.matchedText().toLowerCase(Locale.ROOT))
                        .toList();
        return search.mentions(model, text, scope).stream()
                .map(h -> h.matchedText().toLowerCase(Locale.ROOT))
                .allMatch(w -> known.stream().anyMatch(k -> k.contains(w)));
    }

    /** 每份数据的名称、指标和维度里用到的说法，用来判断一个词是不是只属于某一份数据。 */
    private record Words(
            List<Dataset> datasets,
            Map<String, Set<String>> parts,
            Map<String, Set<String>> anchors) {
        static Words of(SemanticModel model, Scope scope) {
            Map<String, Set<String>> labels = new LinkedHashMap<>();
            Map<String, Set<String>> anchors = new LinkedHashMap<>();
            for (var m : model.metrics()) {
                List<String> uses = model.datasetsOf(m.key());
                if (uses.size() == 1 && SemanticSearch.queryable(model, m, scope)) {
                    labels.computeIfAbsent(uses.getFirst(), k -> new LinkedHashSet<>())
                            .add(m.name());
                    var terms =
                            anchors.computeIfAbsent(uses.getFirst(), k -> new LinkedHashSet<>());
                    anchor(m.name(), terms);
                    m.synonyms().forEach(n -> anchor(n, terms));
                    if (!m.unit().isBlank()) {
                        String unit = "CNY".equals(m.unit()) ? "元" : m.unit();
                        terms.add("多少" + unit);
                        terms.add("几" + unit);
                    }
                }
            }
            List<Dataset> datasets =
                    labels.keySet().stream()
                            .map(k -> model.dataset(k).orElse(null))
                            .filter(Objects::nonNull)
                            .filter(ds -> SemanticSearch.visible(model, ds.domain(), scope))
                            .toList();
            Map<String, Set<String>> parts = new LinkedHashMap<>();
            for (Dataset ds : datasets) {
                Set<String> own = labels.getOrDefault(ds.key(), Set.of());
                own.add(ds.name());
                var terms = anchors.get(ds.key());
                anchor(ds.name(), terms);
                for (var f : ds.fields()) {
                    if (f.sensitivity() > scope.clearance()) {
                        continue;
                    }
                    String key = f.dimension();
                    if (f.description() != null
                            && f.semanticType()
                                    == io.staffos.semantic.model.Enums.SemanticType.MEASURE) {
                        anchor(f.description().split("[：:]", 2)[0], terms);
                    }
                    if (key != null) {
                        model.dimension(key)
                                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                                .ifPresent(d -> own.add(d.name()));
                    }
                }
                Set<String> grams = new HashSet<>();
                own.forEach(label -> grams(label.toLowerCase(Locale.ROOT), grams));
                parts.put(ds.key(), grams);
            }
            return new Words(datasets, parts, anchors);
        }

        /** 仅在可见语义目录中按来源、指标、度量字段和明确量词召回，单字名称保留全词。 */
        private static void anchor(String name, Set<String> terms) {
            String lower = name.strip().toLowerCase(Locale.ROOT);
            if (lower.length() == 1) {
                terms.add(lower);
            }
            for (int i = 0; i + 2 <= lower.length(); i++) {
                terms.add(lower.substring(i, i + 2));
            }
        }

        List<Dataset> relevant(String text) {
            if (datasets.size() <= MAX_SOURCES) {
                return datasets;
            }
            String lower = text.toLowerCase(Locale.ROOT);
            return datasets.stream()
                    .filter(ds -> anchors.get(ds.key()).stream().anyMatch(lower::contains))
                    .toList();
        }

        private static void grams(String label, Set<String> out) {
            for (int i = 0; i < label.length(); i++) {
                for (int n = 2; n <= LONGEST && i + n <= label.length(); n++) {
                    out.add(label.substring(i, i + n));
                }
            }
        }

        /** 问题中还没有依据、又只有这份数据才用的说法，长的优先。 */
        List<String> own(String dataset, String question, boolean[] covered) {
            List<String> out = new ArrayList<>();
            Set<String> mine = parts.getOrDefault(dataset, Set.of());
            for (int n = LONGEST; n >= 2; n--) {
                for (int i = 0; i + n <= question.length(); i++) {
                    String word = question.substring(i, i + n);
                    if (mine.contains(word)
                            && free(covered, i, i + n)
                            && word.codePoints().allMatch(Character::isIdeographic)
                            && !GENERIC.matcher(word).replaceAll("").isEmpty()
                            && !SourceSubject.narrows(datasets, dataset, word)
                            && parts.entrySet().stream()
                                    .noneMatch(e ->
                                            !e.getKey().equals(dataset)
                                                    && e.getValue().contains(word))) {
                        cover(covered, i, i + n);
                        out.add(word);
                    }
                }
            }
            return out;
        }

        private static boolean free(boolean[] covered, int from, int to) {
            for (int i = from; i < to; i++) {
                if (covered[i]) {
                    return false;
                }
            }
            return true;
        }
    }
}

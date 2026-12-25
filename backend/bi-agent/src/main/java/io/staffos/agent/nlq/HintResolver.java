package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Hint;
import io.staffos.semantic.model.Hint.Measure;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 只对缺少指标的问法提供待确认的业务角度，绝不从相关词直接生成答案。 */
public final class HintResolver {
    private static final Pattern MONEY =
            Pattern.compile("金额|多少钱|元|费用|价格|价值|货值|货款|收入|余额|成本|利润|运费|运货费");
    private static final Pattern ITEMS = Pattern.compile("件数|几件|多少件|数量|多少货(?!款|值)");
    private static final Pattern ORDERS = Pattern.compile("几单|多少单|笔数|单数|订单量|几笔");
    private static final Pattern RATIO = Pattern.compile("率|几成|百分之|[%％]");
    private static final Pattern OTHER =
            Pattern.compile(
                    "人数|人次|多久|耗时|天数|到账|净额|目标|周转|预算|申请量|成本|利润|运费|增长率|变化率|货款|运货费|取消|未支付|未付款|复购");
    private static final Pattern PRIVATE = Pattern.compile("手机|电话|身份证|姓名|账号|地址|邮箱|银行卡|密码|客户编号");
    private static final Pattern UNSAFE_SPAN =
            Pattern.compile(
                    "损耗|补了|补货|出库|发走|调拨|入库|报废|丢失|破损|几个人|有几个|人头|新用户|老用户|首单|首购|大客户|特价|打折|折扣|按|不|未|没|非|仅|只|除|取消|退订|撤|拒|失败|无效|净|毛利|发票|票据|借|贷款|成本|运费|利息|余额|欠款|应收|到账|进账|利润|手续费|价格|货值|值多少钱|金额占|人均|平均|最高|最低|排名|同比|环比|趋势|增[速幅]|新客|老客|会员|企业客户|复购|预售|超时|超过|大于|小于|低于|以上|以下|至少|至多|分别|以及|和|同时|还有多少种|每个|手机号|身份证|姓名|账号|地址|几人|几位|多少人|几次|多少次|多少台|几台|人数|次数");
    private static final Pattern CASH = Pattern.compile("钱|款项|总额|实付|块钱|货款|多少元|多少款|的款");
    private static final Pattern PIECES = Pattern.compile("多少件|几件|多少货|多少个商品");
    private static final Pattern DEALS =
            Pattern.compile("几张单|多少张单|张订单|多少桩|几桩|几宗|多少宗|多少笔|多少单|几笔|几单|订单有多少");
    private static final Pattern VISITS = Pattern.compile("逛|访|看过|来看|浏览|进店|进来");
    private static final Pattern PURCHASE = Pattern.compile("买|下单|付费|掏钱|掏了钱|成交|支付|付款|消费");

    private final List<Hint> entries;
    private final QueryService queries;
    private final RuleBasedQuestionParser rules;

    public HintResolver(List<Hint> entries, QueryService queries) {
        this.entries = List.copyOf(entries);
        this.queries = queries;
        this.rules = new RuleBasedQuestionParser(queries);
    }

    /** 按单次请求合并已发布的租户词义，绝不改变共享的部署词表。 */
    public HintResolver withAdditional(List<Hint> additional) {
        return new HintResolver(
                java.util.stream.Stream.concat(entries.stream(), additional.stream()).toList(),
                queries);
    }

    public enum Status {
        UNCHANGED,
        AMBIGUOUS,
        COMPOSED,
        VECTOR,
        VECTOR_ABSTAIN,
        PARTIAL,
        UNRESOLVED
    }

    public record Decision(Status status, ParseOutcome.Clarify reply) {}

    private record Match(Hint hint, Metric metric, String word) {}

    @FunctionalInterface
    public interface Recall {
        VectorMatch find(String span, List<Hint> visible);
    }

    public record VectorMatch(boolean available, String metric) {
        public static VectorMatch unavailable() {
            return new VectorMatch(false, "");
        }

        public static VectorMatch abstain() {
            return new VectorMatch(true, "");
        }
    }

    /** 组合规则无法完整解释的单一片段才可交给向量。已有答案、字面约束和多目标冲突优先。 */
    public Decision vectorFallback(
            Decision previous, String question, SemanticModel model, Scope scope, Recall recall) {
        if (previous.status() == Status.COMPOSED
                || previous.status() == Status.AMBIGUOUS
                || question.length() > 300
                || previous.reply().modelMayAnswer()) {
            return previous;
        }
        var visible =
                visibleTargets(model, scope).stream()
                        .filter(t -> t.hint().topic() != null)
                        .toList();
        if (visible.isEmpty() || !literals(visible, Hint.normalize(question)).isEmpty()) {
            return previous;
        }
        boolean conversion = conversion(question);
        if (!conversion && Calculations.saysShare(question)) {
            return previous.status() == Status.UNCHANGED ? abstain(previous) : previous;
        }
        if (previous.status() == Status.PARTIAL && !conversion) {
            return previous;
        }
        String span = rules.vectorSpan(question, model, scope, conversion);
        if (span == null || PRIVATE.matcher(span).find()) {
            return previous;
        }
        return checkVector(previous, question, model, scope, recall, visible, span, conversion);
    }

    private Decision checkVector(
            Decision previous,
            String question,
            SemanticModel model,
            Scope scope,
            Recall recall,
            List<Target> visible,
            String span,
            boolean conversion) {
        var units = vectorMeasures(span);
        if (units.isEmpty()
                && !span.contains("买卖")
                && !span.contains("流水")
                && !UNSAFE_SPAN.matcher(span).find()) {
            return previous;
        }
        var topic = BusinessIntent.mentionedTopic(span);
        if (conflictingTopic(visible, topic, units, conversion)) {
            return abstain(previous);
        }
        if (!units.isEmpty()
                && visible.stream().noneMatch(t -> units.contains(t.hint().measure()))) {
            return previous;
        }
        if (UNSAFE_SPAN.matcher(span).find() || units.size() > 1) {
            return abstain(previous);
        }
        VectorMatch nearest = recall.find(span, visible.stream().map(Target::hint).toList());
        if (!nearest.available()) {
            return previous;
        }
        var selected =
                visible.stream().filter(t -> t.metric().key().equals(nearest.metric())).toList();
        if (selected.size() != 1
                || !compatible(span, selected.getFirst().hint(), units)
                || !conversion && topic != null && topic != selected.getFirst().hint().topic()) {
            return abstain(previous);
        }
        var target = selected.getFirst();
        if (!valid(question, span, target.metric(), model, scope)) {
            return abstain(previous);
        }
        String name = target.metric().name();
        String rewrite = question.replace(span, name);
        String message = "按「" + rewrite + "」查询吗？" + target.hint().evidence().explanation();
        return new Decision(
                Status.VECTOR,
                new ParseOutcome.Clarify(
                        message,
                        "replace",
                        span,
                        List.of(new ParseOutcome.Clarify.Option(name, name))));
    }

    private static boolean conflictingTopic(
            List<Target> visible,
            Hint.@org.jspecify.annotations.Nullable Topic topic,
            Set<Measure> units,
            boolean conversion) {
        return !conversion
                && topic != null
                && visible.stream().anyMatch(t -> t.hint().topic() == topic)
                && visible.stream()
                        .noneMatch(t ->
                                t.hint().topic() == topic && units.contains(t.hint().measure()));
    }

    private static Decision abstain(Decision previous) {
        return ask(Status.VECTOR_ABSTAIN, previous.reply(), "无法确定统计口径，请补充业务对象和单位。");
    }

    private static boolean conversion(String text) {
        return VISITS.matcher(text).find()
                && PURCHASE.matcher(text).find()
                && (RATIO.matcher(text).find()
                        || text.contains("变成")
                        || text.endsWith("比例")
                        || text.endsWith("百分比"));
    }

    private static Set<Measure> vectorMeasures(String text) {
        String quantity = text.replaceAll("掏了?钱|付完钱|付了钱|付钱", " ");
        var units = measures(quantity);
        if (CASH.matcher(quantity).find()) {
            units.add(Measure.AMOUNT);
        }
        if (PIECES.matcher(quantity).find()) {
            units.add(Measure.ITEMS);
        }
        if (DEALS.matcher(quantity).find()) {
            units.add(Measure.ORDERS);
        }
        if (conversion(text)) {
            units.add(Measure.RATE);
        }
        return units;
    }

    private static boolean compatible(String text, Hint hint, Set<Measure> units) {
        if (!units.isEmpty() && !units.contains(hint.measure())) {
            return false;
        }
        return switch (java.util.Objects.requireNonNull(hint.topic())) {
            case CONVERSION -> conversion(text) && hint.measure() == Measure.RATE;
            case REFUND -> hint.measure() == Measure.AMOUNT && units.contains(Measure.AMOUNT);
            case STOCK -> hint.measure() == Measure.ITEMS && units.contains(Measure.ITEMS);
            case TRADE ->
                    hint.measure() == Measure.ORDERS && units.contains(Measure.ORDERS)
                            || hint.measure() == Measure.AMOUNT
                                    && (units.contains(Measure.AMOUNT)
                                            || text.contains("买卖")
                                            || text.contains("流水"));
        };
    }

    public Decision resolve(
            ParseOutcome.Clarify original, String question, SemanticModel model, Scope scope) {
        var same = new Decision(Status.UNCHANGED, original);
        if (!"append".equals(original.kind())
                || question.length() > 300
                || original.modelMayAnswer()) {
            return same;
        }
        String text = Hint.normalize(question);
        if (text.length() != question.strip().length()) {
            return same;
        }
        var visible = visibleTargets(model, scope);
        var matches = literals(visible, text);
        if (matches.isEmpty()) {
            return compose(original, question, text, model, scope, visible);
        }
        String longest = matches.getFirst().word();
        int start = text.indexOf(longest);
        String span = question.strip().substring(start, start + longest.length());
        String rest = text.substring(0, start) + " " + text.substring(start + longest.length());
        if (matches.stream()
                .anyMatch(m -> !longest.contains(m.word()) || rest.contains(m.word()))) {
            return ask(Status.PARTIAL, original, "问题可能涉及多个业务对象，请分别说明每一项要看的指标。");
        }
        // 先移除时间与已匹配主题，避免把“昨天数码”当成“天数”，把“退货款”拆成“货款”。
        String context = TimePhrases.without(rest, Day.of(queries, scope));
        var measures = measures(text);
        if (measures.size() > 1 || Calculations.saysShare(text) || OTHER.matcher(context).find()) {
            return ask(Status.PARTIAL, original, "请明确要看的数量、金额或比率。若要计算占比，请补充比较范围。");
        }
        return choices(original, question, model, scope, matches, span, longest, measures, false);
    }

    /** 只在词表未命中且本租户声明了对应业务动作时进行组合，不以相似度直接做决定。 */
    private Decision compose(
            ParseOutcome.Clarify original,
            String question,
            String text,
            SemanticModel model,
            Scope scope,
            List<Target> visible) {
        var same = new Decision(Status.UNCHANGED, original);
        if (visible.stream().noneMatch(t -> t.hint().topic() != null)) {
            return same;
        }
        var intent = BusinessIntent.read(TimePhrases.without(text, Day.of(queries, scope)));
        if (intent == null) {
            return same;
        }
        var targets =
                visible.stream()
                        .filter(t -> t.hint().topic() == intent.topic())
                        .sorted(Comparator.comparing(t -> t.metric().key()))
                        .map(t -> new Match(t.hint(), t.metric(), intent.span()))
                        .toList();
        if (targets.isEmpty()) {
            // 限定集只有库存时，问售出件数不能顺带推荐库存件数。保留未配置主题的原始候选。
            var covered =
                    visible.stream()
                            .filter(t ->
                                    t.hint().topic() != null
                                            && intent.measures().contains(t.hint().measure()))
                            .map(t -> t.metric().name())
                            .collect(java.util.stream.Collectors.toSet());
            var remaining =
                    original.options().stream().filter(o -> !covered.contains(o.label())).toList();
            if (remaining.size() == original.options().size()) {
                return same;
            }
            return new Decision(
                    Status.UNRESOLVED,
                    new ParseOutcome.Clarify(
                            remaining.isEmpty()
                                    ? "无法确认符合要求的指标，请补充指标名称或调整数据范围。"
                                    : original.question(),
                            original.kind(),
                            original.text(),
                            remaining));
        }
        int start = text.indexOf(intent.span());
        if (start < 0 || text.lastIndexOf(intent.span()) != start) {
            return ask(Status.PARTIAL, original, "请分别说明要看的指标和时间范围。");
        }
        String span = question.strip().substring(start, start + intent.span().length());
        String rest = text.substring(0, start) + " " + text.substring(start + span.length());
        if (intent.measures().isEmpty()
                || !measures(rest).isEmpty()
                || Calculations.saysShare(rest)
                || OTHER.matcher(TimePhrases.without(rest, Day.of(queries, scope))).find()) {
            return ask(Status.PARTIAL, original, "请补充要统计的对象和单位，涉及比率时请说明分母。");
        }
        return choices(
                original,
                question,
                model,
                scope,
                targets,
                span,
                intent.span(),
                intent.measures(),
                true);
    }

    private record Target(Hint hint, Metric metric) {}

    private List<Target> visibleTargets(SemanticModel model, Scope scope) {
        List<Target> targets = new ArrayList<>();
        for (Hint hint : entries) {
            if (!hint.tenant().equals(scope.tenant())) {
                continue;
            }
            var metric = model.metric(hint.metric()).orElse(null);
            if (metric == null
                    || !SemanticSearch.queryable(model, metric, scope)
                    || !hint.matches(metric)) {
                continue;
            }
            var caliber = model.caliber(hint.evidence().caliber()).orElse(null);
            if (caliber == null
                    || caliber.status() != CaliberStatus.ACTIVE
                    || !caliber.metric().equals(metric.key())) {
                continue;
            }
            targets.add(new Target(hint, metric));
        }
        return targets;
    }

    private static List<Match> literals(List<Target> targets, String text) {
        List<Match> matches = new ArrayList<>();
        for (Target t : targets) {
            t.hint().phrases().stream()
                    .filter(text::contains)
                    .max(Comparator.comparingInt(String::length))
                    .ifPresent(word -> matches.add(new Match(t.hint(), t.metric(), word)));
        }
        matches.sort(
                Comparator.comparingInt((Match m) -> m.word().length())
                        .reversed()
                        .thenComparing(m -> m.metric().key()));
        return matches;
    }

    private Decision choices(
            ParseOutcome.Clarify original,
            String question,
            SemanticModel model,
            Scope scope,
            List<Match> matches,
            String span,
            String longest,
            Set<Measure> measures,
            boolean composed) {
        var choices = new ArrayList<ParseOutcome.Clarify.Option>();
        var reasons = new ArrayList<String>();
        boolean conversion = composed && measures.equals(Set.of(Measure.RATE));
        if (!rules.canReplaceHint(question, span, model, scope, conversion)) {
            return ask(Status.UNRESOLVED, original, "还有条件无法确认，请补充指标名称和筛选范围。");
        }
        int attempts = 0;
        for (Match match : matches) {
            if (!match.word().equals(longest)
                    || !measures.isEmpty() && !measures.contains(match.hint().measure())) {
                continue;
            }
            String name = match.metric().name();
            var option = new ParseOutcome.Clarify.Option(name, name);
            if (choices.contains(option)) {
                continue;
            }
            if (++attempts > 8) {
                break;
            }
            if (valid(question, span, match.metric(), model, scope)) {
                choices.add(option);
                reasons.add(name + "（" + match.hint().evidence().explanation() + "）");
                if (choices.size() == 4) {
                    break;
                }
            }
        }
        if (choices.isEmpty()) {
            return ask(Status.UNRESOLVED, original, "无法确认符合全部条件的指标，请补充业务口径或调整条件。");
        }
        return new Decision(
                composed ? Status.COMPOSED : Status.AMBIGUOUS,
                new ParseOutcome.Clarify(
                        "你想看以下指标吗？" + String.join("、", reasons), "replace", span, choices));
    }

    private static EnumSet<Measure> measures(String text) {
        var out = EnumSet.noneOf(Measure.class);
        if (MONEY.matcher(text).find()) {
            out.add(Measure.AMOUNT);
        }
        if (ITEMS.matcher(text).find()) {
            out.add(Measure.ITEMS);
        }
        if (ORDERS.matcher(text).find()) {
            out.add(Measure.ORDERS);
        }
        if (RATIO.matcher(text).find()) {
            out.add(Measure.RATE);
        }
        return out;
    }

    private static Decision ask(Status status, ParseOutcome.Clarify original, String message) {
        return new Decision(
                status,
                new ParseOutcome.Clarify(message, original.kind(), original.text(), List.of()));
    }

    /** 用与点选相同的改写和规则解析核对条件，试编译不执行、不写结果。 */
    private boolean valid(
            String question, String span, Metric metric, SemanticModel model, Scope scope) {
        var choice = new Turn.Choice("replace", span, metric.name(), metric.name());
        try {
            var parsed =
                    rules.parse(
                            Turn.rewrite(question, choice), model, scope, new Turn(null, choice));
            if (!(parsed instanceof ParseOutcome.Understood understood)
                    || !understood.frame().metrics().equals(List.of(metric.key()))) {
                return false;
            }
            queries.compile(understood.query(), model, scope);
            return true;
        } catch (BiException ex) {
            return false;
        }
    }
}

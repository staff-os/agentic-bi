package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import io.staffos.agent.nlq.TableVocabulary.Hit;
import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 从一次问数中分别提取返回对象、筛选条件和统计方式，执行前不允许静默丢弃约束。 */
public final class TableIntent {
    private TableIntent() {}

    private static final Pattern COUNT =
            Pattern.compile(
                    "(?:多少|几)(?:个|家|部|只|支|座|款|条|笔|所|种|名|位|项|辆|行|间|档|张|艘|单)|(?:公司|城市|证券|股票|企业|院线|影院|电影|指标|记录|门店|订单|客户|产品|品牌|项目|地区|银行|商品|店铺|人员|学校)(?:一共|总共|共有|总计|合计|大概|到底|是|有|数为|数量是)*多少(?:啊|呢|个|$|[?,。])|(?:公司|城市|证券|股票|企业|影院|电影|指标|记录|门店|客户|项目)(?:数量|总数|家数)|多少(?:公司|城市|证券|股票|企业|影院|电影|指标|记录|门店|客户|项目)");
    static final Pattern STRONG_COUNT =
            Pattern.compile(
                    "(?:多少|几)(?:个|家|部|只|支|座|条|所|种|名|位|行|间)(?:公司|企业|城市|证券|股票|电影|影院|门店|客户|品牌|产品|记录|项目|地区|银行|学校)|有几(?:家|只|支|部|座|条)(?:[?啊呢]|$)");
    static final Pattern COMPARISON =
            Pattern.compile(
                    "(不超过|不低于|不少于|不高于|大于等于|小于等于|超过|高于|大于|多于|低于|不到|小于|少于|低过|超出|不足|等于|达到|>=|<=|>|<|=|超|为|是|在)了?\\s*(-?\\d+(?:\\.\\d+)?)(万亿|千亿|百亿|千万|百万|十万|亿|万|千|百)?(%|美元|元|块|股|人次|平方米|平方|平米|平|公里|公斤|[个家人名枚株台套件张次天只瓶支本条辆户岁米块双对箱桶袋])?(以上|以下)?");
    private static final Pattern PENDING =
            Pattern.compile(
                    "大于|小于|高于|低于|不少于|不足|不超过|超过|少于|多于|以上|以下|不到|等于|不止|同时满足|至少|至多|之间|[<>]|除了|剔除|不含|非本|未达|不包括|排名|前[一二三四五六七八九十0-9]|同比|环比|趋势|去年|今年|昨天|今天|[上本这下]个?[月周季]|近\\d+|\\d{2,4}年|占比|比重|比例|增长|下降|去重|不同|还有|、|或者|以及|和|与|及|还是|分别按");
    private static final Pattern TIMED =
            Pattern.compile(
                    "排名|前[一二三四五六七八九十0-9]|同比|环比|趋势|去年|今年|昨天|今天|[上本这下]个?[月周季]|近\\d+|\\d{2,4}年|每[日天月年]");
    private static final Pattern SUM =
            Pattern.compile("合计|总计|总和|求和|一共|加起来|总共|相加|加在一起|总额|共计|累加|合起来|共有|总有|总量|总数|总是多少");
    private static final Pattern AVG = Pattern.compile("平均|均值|算术均");
    private static final Pattern MAX = Pattern.compile("最大|最高|最多|峰值");
    private static final Pattern MIN = Pattern.compile("最小|最低|最少");
    private static final Pattern DETAIL = Pattern.compile("分别|逐条|逐笔|各自|明细|每一条|逐行");
    private static final Pattern UNRESOLVED =
            Pattern.compile("不|没有|排除|之外|或者|(?<![如假])若|[=\\d]|按.+分|排名|每日|每天|每月|每年|所有|哪些|哪家|哪一");

    /** 逐条记录的属性，加在一起没有意义。 */
    private static final Pattern SEPARATE =
            Pattern.compile("日期|时间|年月|年份|编号|编码|代码|号码|单价|[均市收定]盘?价|比率|比例|占比|[率%]");

    private static final Pattern QUANTITY = Pattern.compile("数量|人数|[台件套册个家]数");
    private static final Pattern TOTAL_COUNT =
            Pattern.compile(
                    "(?:公司|企业|区域|城市|股票|证券|项目|产品|门店|客户|记录)(?:一共|总共|共)有多少个?[?。]*$|(?:多少|几)[个家条种]");
    private static final String UNREAD = "没有识别到「";
    private static final String CLARIFY = "请明确要查看的字段、筛选条件，以及要逐条查看还是计算总数。";

    /** 如“门店”既是其他表的渠道别名又是本表字段，仅当所有冲突片段在限定表有精确解释时继续。 */
    public static boolean boundLocally(
            String question,
            SemanticModel all,
            SemanticModel limited,
            Scope scope,
            Turn turn,
            List<String> datasets,
            ParseOutcome.Understood local) {
        if (datasets.size() != 1
                || turn.previous() != null
                || turn.choice() != null
                || local.source().startsWith("verified:")) {
            return false;
        }
        var ds = limited.dataset(datasets.getFirst()).orElseThrow();
        var fields = TableVocabulary.build(limited, ds, scope);
        if (fields == null) {
            return false;
        }
        Set<String> missing = new LinkedHashSet<>(local.frame().filtered());
        missing.addAll(local.frame().dimensions());
        missing.removeIf(k -> ds.fieldForDimension(k).isPresent());
        var matches = new SemanticSearch().mentions(all, question, scope);
        for (var key : missing) {
            var mentions =
                    matches.stream()
                            .filter(h ->
                                    key.equals(h.key()) && h.kind() != SemanticSearch.Kind.METRIC)
                            .toList();
            if (mentions.isEmpty()
                    || mentions.stream()
                            .anyMatch(h ->
                                    fields.dimensions().stream()
                                            .noneMatch(d ->
                                                    d.name().equalsIgnoreCase(h.matchedText())))) {
                return false;
            }
        }
        return true;
    }

    public static ParseOutcome parse(
            QuestionParser parser,
            RuleBasedQuestionParser rules,
            String message,
            SemanticModel limited,
            Scope scope,
            Turn turn,
            List<String> datasets,
            String modelId,
            ParseOutcome.@Nullable Understood local) {
        if (datasets.size() == 1
                && turn.previous() == null
                && turn.choice() == null
                && (local == null || !local.source().startsWith("verified:"))) {
            // 先在限定后的目录核对歧义，单表快捷解析不能替用户选列。
            if (local == null
                    && !limited.metrics().isEmpty()
                    && rules.parse(message, limited, scope, turn) instanceof ParseOutcome.Clarify c
                    && "value".equals(c.kind())) {
                return c;
            }
            var selected = parser.table(message, limited, scope, datasets.getFirst(), modelId);
            if (selected.isPresent()) {
                return selected.get();
            }
        }
        return check(
                message,
                limited,
                scope,
                turn,
                datasets,
                parser.parse(message, limited, scope, turn, modelId, false));
    }

    public static ParseOutcome check(
            String question,
            SemanticModel model,
            Scope scope,
            Turn turn,
            List<String> datasets,
            ParseOutcome parsed) {
        if (parsed instanceof ParseOutcome.Understood u && u.source().startsWith("verified:")) {
            return parsed;
        }
        String text = TableVocabulary.normalize(question);
        if (turn.choice() == null && turn.previous() == null && datasets.size() == 1) {
            var ds = model.dataset(datasets.getFirst()).orElse(null);
            if (ds != null) {
                var vocabulary = TableVocabulary.build(model, ds, scope, true);
                if (vocabulary != null) {
                    ParseOutcome table = resolve(question, text, vocabulary, parsed);
                    if (table instanceof ParseOutcome.Understood u) {
                        return continued(u, parsed);
                    }
                    // 单表识别不处理时间、排名和多列，这些由常规解析给出。
                    ParseOutcome general =
                            report(
                                    question,
                                    text,
                                    vocabulary,
                                    guard(question, text, model, parsed));
                    return general instanceof ParseOutcome.Understood
                            ? general
                            : unclear(table, general);
                }
            }
        }
        return guard(question, text, model, parsed);
    }

    /** 常规解析不知道报表列能不能相加，也会把筛选用的列当成计数对象，这两种结果不能采用。 */
    private static ParseOutcome report(
            String question, String text, TableVocabulary dict, ParseOutcome general) {
        if (!(general instanceof ParseOutcome.Understood u)) {
            return general;
        }
        var q = u.query();
        var filtered = leaves(q).stream().map(f -> String.valueOf(f.field())).toList();
        boolean counted = false;
        for (var ref : q.metrics()) {
            for (var column : dict.columns()) {
                for (var entry : column.metrics().entrySet()) {
                    if (!entry.getValue().key().equals(ref.metric())) {
                        continue;
                    }
                    boolean records = entry.getKey() == AggFunction.COUNT;
                    counted |= records || QUANTITY.matcher(column.name()).find();
                    if (records && filtered.contains(column.dimension())
                            || entry.getKey() == AggFunction.SUM
                                    && !q.detailRows()
                                    && SEPARATE.matcher(column.name()).find()) {
                        return clarify(question, CLARIFY, Unclear.AGGREGATION);
                    }
                }
            }
        }
        if (!compared(text, q)) {
            return clarify(question, "有数值条件没有用上，请写明是哪一列以及比较范围。", Unclear.NESTED);
        }
        return !counted && TOTAL_COUNT.matcher(text).find()
                ? clarify(question, "请明确要计数的对象，以及是否需要去重。", Unclear.AGGREGATION)
                : general;
    }

    /** 问题写了「大于 100」一类条件时，查询里必须有数值筛选。 */
    private static boolean compared(String text, SemanticQuery q) {
        boolean asked =
                COMPARISON
                        .matcher(text)
                        .results()
                        .anyMatch(m -> m.group(5) != null || !m.group(1).matches("[为是在]|达到|等于|="));
        return !asked
                || q.having() != null
                || leaves(q).stream().anyMatch(f -> f.value() instanceof Number);
    }

    private static List<FilterNode> leaves(SemanticQuery q) {
        FilterNode where = q.filters();
        return where == null ? List.of() : where.leaves();
    }

    /** 常规解析能指出没读懂的是哪几个字，比单表识别的说明具体。口径没有发布时仍以单表的为准。 */
    private static ParseOutcome unclear(ParseOutcome table, ParseOutcome general) {
        if (!(table instanceof ParseOutcome.Clarify t)
                || !(general instanceof ParseOutcome.Clarify g)) {
            return table;
        }
        Unclear why = t.reason();
        // 常规解析只说「大于 10 需要分组」时，没读懂的词才是真正的原因。
        if (t.question().startsWith(UNREAD) && !g.question().startsWith(UNREAD)) {
            return t;
        }
        return why == null || why == Unclear.UNPUBLISHED || "append".equals(g.kind())
                ? t
                : g.because(why);
    }

    /** 两种解析读到的条件相同时，采用常规解析的问数帧，下一轮可以接着问。 */
    private static ParseOutcome.Understood continued(
            ParseOutcome.Understood table, ParseOutcome general) {
        return general instanceof ParseOutcome.Understood g
                        && TableFollowUp.same(table.query(), g.query())
                ? new ParseOutcome.Understood(
                        table.query(),
                        g.frame().withUnderstood(table.frame().understood()),
                        table.source(),
                        null,
                        table.engine())
                : table;
    }

    /** 问题要的是平均、最大或最小，而某个指标不是这样算的。 */
    private static boolean incompatible(String text, SemanticModel model, SemanticQuery q) {
        if (!q.dimensions().isEmpty() || !q.orderBy().isEmpty() || !q.derived().isEmpty()) {
            return false;
        }
        String rest = text;
        List<AggFunction> computed = new ArrayList<>();
        for (MetricRef ref : q.metrics()) {
            var target = model.metric(ref.metric()).orElse(null);
            if (target == null) {
                return false;
            }
            String caliber = ref.caliber() != null ? ref.caliber() : target.defaultCaliber();
            var definition = caliber == null ? null : model.caliber(caliber).orElse(null);
            var agg = definition == null ? null : definition.aggregation();
            if (agg == null) {
                return false;
            }
            computed.add(agg.fn());
            rest = rest.replace(TableVocabulary.normalize(target.name()), "");
        }
        AggFunction asked = statistic(rest);
        return asked != null && computed.stream().anyMatch(fn -> fn != asked);
    }

    private static @Nullable AggFunction statistic(String rest) {
        if (rest.matches(".*(平均值|求平均|平均是多少|平均为多少).*")) {
            return AggFunction.AVG;
        }
        if (rest.matches(".*(最[大高]值.*|最[高大多](是|为|有)?多少.?)")) {
            return AggFunction.MAX;
        }
        if (rest.matches(".*(最[小低]值.*|最[低小少](是|为|有)?多少.?)")) {
            return AggFunction.MIN;
        }
        return rest.matches(".*(加总|求和|加起来|总和).*") ? AggFunction.SUM : null;
    }

    private static ParseOutcome guard(
            String question, String text, SemanticModel model, ParseOutcome parsed) {
        if (!(parsed instanceof ParseOutcome.Understood u)) {
            return parsed;
        }
        var q = u.query();
        if (incompatible(text, model, q)) {
            return clarify(question, "统计方式与指标口径不符，请确认求和、均值或极值。", Unclear.AGGREGATION);
        }
        boolean counting = STRONG_COUNT.matcher(text).find();
        if (counting || DETAIL.matcher(text).find() && text.matches(".*(逐条|明细|逐行|逐笔).*")) {

            if (counting && q.metrics().size() == 1) {
                var ref = q.metrics().getFirst();
                var metric = model.metric(ref.metric()).orElse(null);
                if (metric != null) {
                    var id = ref.caliber() == null ? metric.defaultCaliber() : ref.caliber();
                    if (id == null) {
                        return clarify(question, CLARIFY, Unclear.UNPUBLISHED);
                    }
                    var c = model.caliber(id).orElse(null);
                    var agg = c == null ? null : c.aggregation();
                    if (agg != null
                            && (agg.fn() == AggFunction.COUNT
                                    || agg.fn() == AggFunction.COUNT_DISTINCT)) {
                        return parsed;
                    }
                }
            }
            if (!counting && q.detailRows()) {
                return parsed;
            }
            return clarify(question, "请确认统计对象和粒度，当前指标不能代替要求的计数或明细。", Unclear.AGGREGATION);
        }
        return parsed;
    }

    private static ParseOutcome clarify(String question, String text, Unclear reason) {
        return new ParseOutcome.Clarify(text, "replace", question, List.of()).because(reason);
    }

    record Condition(Hit hit, int end, FilterNode filter) {}

    record Request(
            List<Hit> targets,
            Map<Column, Set<String>> values,
            List<Condition> conditions,
            boolean either,
            String remaining) {}

    private static ParseOutcome resolve(
            String question, String text, TableVocabulary dict, ParseOutcome prior) {
        var hits = TableNames.complete(text, dict, dict.hits(text));
        if (hits.isEmpty() && !COUNT.matcher(text).find()) {
            return prior instanceof ParseOutcome.Clarify c
                    ? c.because(Unclear.VALUE)
                    : clarify(question, CLARIFY, Unclear.VALUE);
        }
        var request = read(text, hits);
        if (request == null) {
            return clarify(question, CLARIFY, Unclear.NESTED);
        }
        String rest =
                request.remaining()
                        .replace(" ", "")
                        .replace("有没有", "有")
                        .replace("不好意思", "")
                        .replaceAll("[能是可好]不[能是可好]", "");
        if (PENDING.matcher(rest).find() || UNRESOLVED.matcher(rest).find()) {
            return clarify(
                    question,
                    "有筛选、比较或时间范围尚未绑定，请明确字段和条件。",
                    TIMED.matcher(rest).find() ? Unclear.TIME_OR_RANK : Unclear.NESTED);
        }
        return bind(question, dict, prior, request, rest);
    }

    static List<AggFunction> operations(String rest) {
        var operations = new ArrayList<AggFunction>();
        if (SUM.matcher(rest).find()) {
            operations.add(AggFunction.SUM);
        }
        if (AVG.matcher(rest).find()) {
            operations.add(AggFunction.AVG);
        }
        if (MAX.matcher(rest).find()) {
            operations.add(AggFunction.MAX);
        }
        if (MIN.matcher(rest).find()) {
            operations.add(AggFunction.MIN);
        }
        return operations;
    }

    /**
     * 要返回的列和统计方式。
     *
     * @param rows 逐条列出，不汇总
     */
    private record Wanted(Column column, AggFunction operation, boolean rows) {}

    private static ParseOutcome bind(
            String question,
            TableVocabulary dict,
            ParseOutcome prior,
            Request request,
            String rest) {
        Set<Column> requested = new LinkedHashSet<>();
        request.targets().forEach(h -> requested.add(h.column()));
        Set<Column> bound = new LinkedHashSet<>(request.values().keySet());
        request.conditions().forEach(c -> bound.add(c.hit().column()));
        Wanted wanted = null;
        if (requested.isEmpty()) {
            wanted = implied(dict, request.remaining(), rest, bound);
        } else if (requested.size() == 1 && !STRONG_COUNT.matcher(rest).find()) {
            Column column = requested.iterator().next();
            if (TableTarget.another(rest, column)) {
                return clarify(question, CLARIFY, Unclear.SEVERAL);
            }
            wanted = read(column, rest);
        }
        if (wanted == null) {
            return clarify(
                    question,
                    requested.isEmpty() && COUNT.matcher(rest).find()
                            ? "请明确要计数的对象，以及是否需要去重。"
                            : CLARIFY,
                    requested.size() > 1 ? Unclear.SEVERAL : Unclear.AGGREGATION);
        }
        var target = wanted.column();
        var metric = target.metric(wanted.operation());
        if (metric == null) {
            return clarify(question, "当前数据集没有与所需统计方式对应的已发布指标。", Unclear.UNPUBLISHED);
        }
        if (request.conditions().isEmpty()
                && request.values().isEmpty()
                && !complete(rest, target, wanted.rows())) {
            return prior instanceof ParseOutcome.Clarify c
                    ? c.reason() == null ? c.because(Unclear.VALUE) : c
                    : clarify(question, CLARIFY, Unclear.VALUE);
        }
        bound.add(target);
        var unread = TableUnread.words(request.remaining(), bound, dict);
        if (!unread.isEmpty()) {
            return clarify(
                    question,
                    UNREAD + String.join("」「", unread) + "」，忽略它会影响结果。请写出完整名称，或说明对应哪一列。",
                    Unclear.VALUE);
        }
        return query(
                question, dict, request, target, metric.key(), wanted.rows(), wanted.operation());
    }

    /** 问题没有写出数值列名时，先看是数记录还是读取表里的数字。 */
    private static @Nullable Wanted implied(
            TableVocabulary dict, String remaining, String rest, Set<Column> bound) {
        var choice = TableTarget.find(remaining, dict, bound);
        if (choice != null && !choice.counting()) {
            var wanted = read(choice.column(), rest);
            return wanted != null
                            && wanted.rows()
                            && choice.total()
                            && !dict.units()
                            && !DETAIL.matcher(rest).find()
                    ? new Wanted(wanted.column(), AggFunction.SUM, false)
                    : wanted;
        }
        Column target = choice == null ? null : choice.column();
        if (target == null && COUNT.matcher(rest).find()) {
            Column named = entity(dict, rest);
            target = named == null || bound.contains(named) ? null : named;
        }
        if (target == null
                || DETAIL.matcher(rest).find()
                || AVG.matcher(rest).find()
                || MAX.matcher(rest).find()
                || MIN.matcher(rest).find()) {
            return null;
        }
        return new Wanted(target, AggFunction.COUNT, false);
    }

    private static @Nullable Wanted read(Column column, String text) {
        // 「全国最低价」这类列本身就是统计结果，不再取一次最低。
        String label = column.name();
        String rest = text;
        for (String word : List.of("最低", "最高", "最大", "最小", "平均", "总数", "总量", "合计", "累计")) {
            rest = label.contains(word) ? rest.replace(word, "") : rest;
        }
        var operations = operations(rest);
        if (operations.size() > 1 || !operations.isEmpty() && DETAIL.matcher(rest).find()) {
            return null;
        }
        return operations.isEmpty()
                ? new Wanted(column, AggFunction.SUM, true)
                : new Wanted(column, operations.getFirst(), false);
    }

    private static boolean complete(String rest, Column target, boolean rows) {
        if (rows && !DETAIL.matcher(rest).find()) {
            return false;
        }
        String label = TableVocabulary.normalize(target.name());
        String residue =
                rest.replace(label, "")
                        .replaceAll("请问|请|查询|我想知道|统计|一共|总共|个|多少|几|家|有|是|条|行|吗|呢|[?。]", "");
        return residue.replaceAll("分别|各自|逐行|逐条|明细|总和|求和|平均值|平均|最小值|最大值|最[高低大小多少]|合计", "").isEmpty();
    }

    private static @Nullable Column entity(TableVocabulary dict, String rest) {
        var dims =
                dict.dimensions().stream()
                        .filter(d -> d.metric(AggFunction.COUNT) != null)
                        .toList();
        var named =
                dims.stream()
                        .filter(d -> rest.contains(TableVocabulary.normalize(d.name())))
                        .toList();
        var noun =
                Pattern.compile(
                                "(?:多少|几)(?:个|家|座|条|种|所|名|间)?(公司|企业|城市|证券|股票|电影|影院|门店|客户|品牌|产品|项目|地区|银行|学校)")
                        .matcher(rest);
        if (named.isEmpty() && noun.find()) {
            String subject = noun.group(1);
            String words =
                    switch (subject) {
                        case "公司", "企业", "股票", "证券" -> "公司|企业|证券|股票|代码|简称|名称";
                        case "电影" -> "电影|影片|片名|名称";
                        case "客户" -> "客户|顾客|用户";
                        default -> subject;
                    };
            var options =
                    dims.stream().filter(d -> d.name().matches(".*(" + words + ").*")).toList();
            if (options.size() == 1) {
                return options.getFirst();
            }
            if (options.isEmpty()) {
                return null;
            }
        }
        if (named.size() == 1) {
            return named.getFirst();
        }
        var labels =
                dims.stream()
                        .filter(d ->
                                d.name()
                                        .matches(
                                                ".*(名称|简称|城市|公司|股票|证券|指标|院线|影片|地区|品牌|客户|影院|产品|企业|门店|项目|名称|姓名)$"))
                        .toList();
        if (labels.size() == 1) {
            return labels.getFirst();
        }
        return dims.size() == 1 ? dims.getFirst() : null;
    }

    private static @Nullable Request read(String text, List<Hit> hits) {
        var targets = new ArrayList<Hit>();
        Map<Column, Set<String>> values = new LinkedHashMap<>();
        List<Condition> conditions = new ArrayList<>();
        var remaining = new StringBuilder(text);
        int end = 0;
        for (int i = 0; i < hits.size(); i++) {
            var h = hits.get(i);
            if (h.start() < end) {
                return null;
            }
            int next = i + 1 == hits.size() ? text.length() : hits.get(i + 1).start();
            if (next < h.end()) {
                return null;
            }
            end = h.end();
            if (h.entity()) {
                values.computeIfAbsent(h.column(), k -> new LinkedHashSet<>()).add(h.value());
            } else {
                String tail = text.substring(end, next);
                var m = COMPARISON.matcher(tail);
                if (m.find()
                        && m.start() <= 9
                        && !tail.substring(0, m.start()).matches(".*[和与或,;。].*")) {
                    String op = operator(m.group(1), m.group(5));
                    if (op == null) {
                        return null;
                    }
                    BigDecimal number =
                            scale(m.group(2), m.group(3), m.group(4), h.column().name());
                    if (number == null) {
                        return null;
                    }
                    end += m.end();
                    conditions.add(
                            new Condition(h, end, FilterNode.leaf(h.column().field(), op, number)));
                } else {
                    targets.add(h);
                }
            }
            remaining.replace(h.start(), end, " ".repeat(end - h.start()));
        }
        return combine(text, hits, targets, values, conditions, remaining);
    }

    private static @Nullable Request combine(
            String text,
            List<Hit> hits,
            List<Hit> targets,
            Map<Column, Set<String>> values,
            List<Condition> conditions,
            StringBuilder remaining) {
        boolean either = false;
        for (int i = 1; i < hits.size(); i++) {
            var left = hits.get(i - 1);
            var right = hits.get(i);
            int start =
                    conditions.stream()
                            .filter(c -> c.hit().equals(left))
                            .mapToInt(Condition::end)
                            .findFirst()
                            .orElse(left.end());
            if (start > right.start()) {
                return null;
            }
            String gap = text.substring(start, right.start());
            if (!gap.matches(".*(?:或者|或是|或|和|与|以及|并且|而且|同时|还有|及|、).*")) {
                continue;
            }
            boolean or = gap.contains("或");
            if (left.entity() && right.entity() && left.column().equals(right.column())) {
                if (gap.length() > 12 || !gap.matches("(?:和|与|或|还有|以及|或者|[、,]|那个|这个|及|还有那个)+")) {
                    return null;
                }
            } else if (!constrains(left, conditions) || !constrains(right, conditions)) {
                return null;
            } else if (or) {
                // 「或」和「且」混在一起时有多种理解，只处理恰好两个条件。
                if (conditions.size() + values.size() != 2 || hits.size() - targets.size() != 2) {
                    return null;
                }
                either = true;
            }
            remaining.replace(
                    start,
                    right.start(),
                    Pattern.compile("或者|或是|或|和|与|以及|并且|而且|同时|还有|及|、")
                            .matcher(gap)
                            .replaceAll(m -> " ".repeat(m.group().length())));
        }
        return new Request(targets, values, conditions, either, remaining.toString());
    }

    private static boolean constrains(Hit hit, List<Condition> conditions) {
        return hit.entity() || conditions.stream().anyMatch(c -> c.hit().equals(hit));
    }

    static @Nullable String operator(String op, @Nullable String suffix) {
        if (suffix != null) {
            return suffix.equals("以上") ? "gte" : "lte";
        }
        return switch (op) {
            case "低于", "不到", "小于", "少于", "低过", "不足", "<" -> "lt";
            case "不超过", "不高于", "小于等于", "<=" -> "lte";
            case "不低于", "不少于", "大于等于", ">=" -> "gte";
            case "为", "是", "=", "等于", "达到" -> "eq";
            case "在" -> null;
            default -> "gt";
        };
    }

    static @Nullable BigDecimal scale(
            String raw, @Nullable String magnitude, @Nullable String unit, String name) {
        if (raw.length() > 24) {
            return null;
        }
        var number = new BigDecimal(raw);
        if ("%".equals(unit) && !name.matches(".*(%|％|率|同比|环比|占比|涨幅|跌幅|增速|换手|涨跌).*")) {
            return null;
        }
        String header = TableVocabulary.normalize(name);
        if ("美元".equals(unit) && !header.contains("美元")) {
            return null;
        }
        if ("股".equals(unit) && !header.contains("股")) {
            return null;
        }
        if (unit != null && unit.startsWith("平") && !header.matches(".*(平|面积|m2|m²).*")) {
            return null;
        }
        if (magnitude == null && (unit == null || "%".equals(unit))) {
            return number;
        }
        if (header.contains("%")) {
            return null;
        }
        // 无单位标注时不能假设底表一定存元、平方米或股。
        int base = unitExponent(header);
        if (base < 0) {
            return magnitude == null ? number : null;
        }
        int places =
                magnitude == null
                        ? 0
                        : switch (magnitude) {
                            case "十万" -> 5;
                            case "百万" -> 6;
                            case "千万" -> 7;
                            case "百亿" -> 10;
                            case "千亿" -> 11;
                            case "百" -> 2;
                            case "千" -> 3;
                            case "万" -> 4;
                            case "亿" -> 8;
                            default -> 12;
                        };
        return number.scaleByPowerOfTen(places - base);
    }

    private static int unitExponent(String header) {
        if (header.contains("万亿")) {
            return 12;
        }
        if (header.contains("千亿")) {
            return 11;
        }
        if (header.contains("百亿")) {
            return 10;
        }
        if (header.contains("亿")) {
            return 8;
        }
        if (header.contains("千万")) {
            return 7;
        }
        if (header.contains("百万")) {
            return 6;
        }
        if (header.contains("十万")) {
            return 5;
        }
        if (header.contains("万")) {
            return 4;
        }
        if (header.contains("千")) {
            return 3;
        }
        return header.matches(".*(元|平方米|平米|人次|[(]股[)]).*") ? 0 : -1;
    }

    static ParseOutcome query(
            String question,
            TableVocabulary dict,
            Request req,
            Column target,
            String metric,
            boolean detail,
            AggFunction operation) {
        List<FilterNode> filters = new ArrayList<>();
        List<DimensionRef> dims = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        String label = target.name();
        notes.add(
                (detail
                                ? "明细"
                                : switch (operation) {
                                    case COUNT -> "计数";
                                    case AVG -> "平均";
                                    case MIN -> "最小";
                                    case MAX -> "最大";
                                    default -> "合计";
                                })
                        + "："
                        + label);
        for (var entry : req.values().entrySet()) {
            var field = entry.getKey();
            var vals = List.copyOf(entry.getValue());
            filters.add(
                    FilterNode.leaf(
                            field.dimension(),
                            vals.size() == 1 ? "eq" : "in",
                            vals.size() == 1 ? vals.getFirst() : vals));
            notes.add((req.either() ? "或 " : "") + field.name() + "：" + String.join("、", vals));
            if (detail && vals.size() > 1) {
                dims.add(DimensionRef.of(field.dimension()));
            }
        }
        for (var condition : req.conditions()) {
            var leaf = condition.filter();
            filters.add(leaf);
            var sign =
                    switch (java.util.Objects.requireNonNull(leaf.op())) {
                        case "gt" -> ">";
                        case "lt" -> "<";
                        case "gte" -> "≥";
                        case "lte" -> "≤";
                        default -> "=";
                    };
            notes.add(
                    (req.either() ? "或 " : "")
                            + condition.hit().column().name()
                            + sign
                            + leaf.value());
        }
        if (detail && req.values().isEmpty()) {
            var candidates = dict.dimensions();
            if (candidates.isEmpty()) {
                return clarify(question, "缺少可用于区分明细行的维度。", Unclear.UNPUBLISHED);
            }
            var by =
                    candidates.stream()
                            .filter(c -> c.name().matches(".*(名称|简称|公司|城市|地区|品牌|产品)"))
                            .findFirst()
                            .orElse(candidates.getFirst());
            dims.add(DimensionRef.of(by.dimension()));
        }
        var where =
                filters.isEmpty()
                        ? null
                        : filters.size() == 1
                                ? filters.getFirst()
                                : req.either()
                                        ? new FilterNode(null, filters, null, null, null)
                                        : FilterNode.and(filters);
        var options = detail ? new SemanticQuery.Options("detail", null, "prefer", null) : null;
        var q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(MetricRef.of(metric)),
                        List.of(),
                        dims,
                        where,
                        null,
                        null,
                        List.of(),
                        null,
                        options);
        return new ParseOutcome.Understood(
                q, QuestionFrame.fromQuery(q, notes), "table", null, "规则引擎");
    }
}

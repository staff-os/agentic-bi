package io.staffos.agent;

import io.staffos.agent.nlq.ClarificationDetails;
import io.staffos.agent.nlq.GroupingTerms;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QueryRequirements;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.agent.nlq.TimeChoice;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 所有解析路径共享的执行前核对。明确要求的输出单位、排列方向不能在解析时消失。 */
final class OutputRequirements {
    private static final Pattern UNIT =
            Pattern.compile(
                    "(?:多少|几)\\s*(千克|公斤|毫克|克|吨|毫升|升|公升|立方米|立方|平方米|平方公里|公里|千米|厘米|毫米|米|小时|分钟|秒钟?|天|千瓦时|度|美元|欧元|人民币)[呢吗啊呀]?[。?？!！]?$");

    private OutputRequirements() {}

    static ParseOutcome check(String message, ParseOutcome outcome, SemanticModel model) {
        return check(message, outcome, model, null);
    }

    static ParseOutcome check(
            String message, ParseOutcome outcome, SemanticModel model, @Nullable LocalDate today) {
        return check(message, outcome, model, today, null);
    }

    static ParseOutcome check(
            String message,
            ParseOutcome outcome,
            SemanticModel model,
            Scope scope,
            QueryService queries) {
        var choices =
                outcome instanceof ParseOutcome.Clarify
                        ? new MetricChoices(
                                message,
                                model,
                                scope,
                                new RuleBasedQuestionParser(queries),
                                queries)
                        : null;
        return check(message, outcome, model, queries.today(), choices);
    }

    private static ParseOutcome check(
            String message,
            ParseOutcome outcome,
            SemanticModel model,
            @Nullable LocalDate today,
            @Nullable MetricChoices choices) {
        if (outcome instanceof ParseOutcome.Clarify clarification) {
            var missing = ClarificationDetails.calculation(message);
            if (missing != null
                    && !"dataset".equals(clarification.kind())
                    && clarification.recall() == null) {
                return new ParseOutcome.Clarify(
                        missing + "请编辑原问题后重试。",
                        "revise",
                        message,
                        List.of(),
                        false,
                        null,
                        clarification.reason());
            }
            return checkedOptions(message, clarification, model, choices);
        }
        var parsed = (ParseOutcome.Understood) outcome;
        var sorted = DatasetPicker.ordered(message, parsed);
        var q = sorted.query();
        if (message.matches(".*(?:逐行|每(?:一)?(?:条|行|笔)).*(?:乘以|乘上|×).*(?:汇总|合计|求和|加总).*")
                && q.metrics().stream()
                        .map(io.staffos.query.protocol.SemanticQuery.MetricRef::projection)
                        .filter(java.util.Objects::nonNull)
                        .noneMatch(p -> "row_cost".equals(p.operation()))) {
            return clarify(message, "无法核实逐行计算的数量、单价或计价单位，请确认两个字段来自同一明细行。");
        }
        if (message.contains("加权")
                && q.metrics().stream()
                        .map(io.staffos.query.protocol.SemanticQuery.MetricRef::projection)
                        .filter(java.util.Objects::nonNull)
                        .noneMatch(p -> "weighted_price".equals(p.operation()))) {
            return clarify(message, "请先确认需要加权的数值、权重字段、单位及有效记录范围，不能改用等权平均。");
        }
        var fault = QueryRequirements.problem(message, q, model, today);
        if (fault != null) {
            return clarify(message, fault);
        }
        if (io.staffos.agent.nlq.SpokenScope.lostPairs(message, q)) {
            return clarify(message, "无法保持两组条件的配对关系，请分别说明每组需要满足哪些条件。");
        }
        if (GroupingTerms.conflicts(message, q, model)) {
            return clarify(message, "无法确认分组范围，请说明只需要按哪些维度统计。");
        }
        var ascending = SpokenOrder.direction(message);
        if (ascending != null
                && (q.orderBy().isEmpty()
                        || q.orderBy().getFirst().desc() == ascending
                        || SpokenOrder.direction(SpokenOrder.withoutDirection(message)) != null)) {
            return clarify(message, "无法确认排序依据和方向，请说明按哪个结果升序或降序排列。");
        }
        return checkUnit(message, sorted, model);
    }

    /** 把原本要在选指标后才展示的改问提前，让用户一次确认完整问法。只试编译原有候选。 */
    static ParseOutcome.Clarify metricChoices(
            String message,
            ParseOutcome.Clarify c,
            SemanticModel model,
            Scope scope,
            RuleBasedQuestionParser rules,
            QueryService queries) {
        return new MetricChoices(message, model, scope, rules, queries).offer(c);
    }

    /** 不能让忽略了条件的改问成为可直接提交的等价选项。 */
    private static ParseOutcome.Clarify checkedOptions(
            String message,
            ParseOutcome.Clarify c,
            SemanticModel model,
            @Nullable MetricChoices choices) {
        if (!"replace".equals(c.kind())
                || c.options().isEmpty()
                || c.text().isBlank()
                || !message.contains(c.text())) {
            return c;
        }
        // 替换片段若同时出现在分组和已选指标名中，整句替换会连同刚确认的指标一起改掉。
        if (message.indexOf(c.text()) != message.lastIndexOf(c.text())) {
            return new ParseOutcome.Clarify(
                    "待修改的名称在问题中出现多次。请编辑原问题，分别写明要使用的指标和条件。",
                    "revise",
                    message,
                    List.of(),
                    false,
                    c.recall(),
                    c.reason());
        }
        if (unitChoice(message, c, model)) {
            return c;
        }
        var safe =
                c.options().stream()
                        .filter(o ->
                                operands(message, c, o.value(), model)
                                        || !QueryRequirements.wouldDrop(
                                                message, message.replace(c.text(), o.value()))
                                        || TimeChoice.permitted(message, c.text(), o.value())
                                        || ClarificationOptions.alternative(
                                                message, c.text(), o.value(), model)
                                        || choices != null
                                                && message.equals(c.text())
                                                && choices.replays(o.value()))
                        .toList();
        if (safe.size() == c.options().size()) {
            if (!message.equals(c.text())
                    || !c.modelMayAnswer()
                            && safe.stream()
                                    .noneMatch(o -> operands(message, c, o.value(), model))) {
                return c;
            }
            return new ParseOutcome.Clarify(
                    c.question().replaceFirst("。可以改问：$", "。") + "选择下方问法会改变原有范围或口径，请确认后再选。",
                    c.kind(),
                    c.text(),
                    safe,
                    c.modelMayAnswer(),
                    c.recall(),
                    c.reason());
        }
        String reason =
                c.question().replaceFirst("[，,]?(?:可以|可先)(?:先)?(?:改问|看|换成|改为).*?$", "").strip();
        return new ParseOutcome.Clarify(
                reason + "请确认原有条件和口径，不能省略未核实的要求。",
                safe.isEmpty() ? "revise" : c.kind(),
                safe.isEmpty() ? message : c.text(),
                safe,
                false,
                c.recall(),
                c.reason());
    }

    /** 可以明确建议分别查看两个原始指标，前提是时间、范围、操作数和顺序原样保留。 */
    private static boolean operands(
            String message, ParseOutcome.Clarify c, String suggestion, SemanticModel model) {
        if (!message.equals(c.text()) || message.length() > 180) {
            return false;
        }
        var arithmetic =
                Pattern.compile(
                                "^((?:昨[天日]|今[天日]|(?:上|本|这)个?(?:周|月|季度|年)|(?:[0-9]{4}年)?[0-9]{1,2}月)?)的?(.{1,36}?)(减去|加上|除以|占)(.{1,36}?)(?:的?比例|的?比值|是多少|多少)?[？?。]?$")
                        .matcher(message);
        if (!arithmetic.matches()) {
            return false;
        }
        var left = arithmetic.group(2);
        var right = arithmetic.group(4);
        for (var name : List.of(left, right)) {
            if (model.metrics().stream().filter(m -> m.name().equals(name)).count() != 1) {
                return false;
            }
        }
        String prefix = Pattern.quote(arithmetic.group(1));
        String link = arithmetic.group(3).equals("占") ? "(?:和|与|除以)" : "(?:和|与)";
        return suggestion.matches(
                prefix
                        + "的?"
                        + Pattern.quote(left)
                        + link
                        + Pattern.quote(right)
                        + "(?:是多少|多少)?[？?。]?");
    }

    /** 词义映射可用同单位的正式指标承接量词，不能把件数改成金额或抹去其他限制。 */
    private static boolean unitChoice(String message, ParseOutcome.Clarify c, SemanticModel model) {
        var measured =
                Pattern.compile("(.{1,28}?)(?:多少|几)(元|钱|人民币|件(?:商品|货品|货)?|单|笔)[？?]?$")
                        .matcher(c.text());
        if (c.modelMayAnswer()
                || !measured.matches()
                || message.indexOf(c.text()) != message.lastIndexOf(c.text())) {
            return false;
        }
        String core = measured.group(1);
        String amount = measured.group(2);
        String unit = amount.startsWith("件") ? "件" : "钱".equals(amount) ? "人民币" : canonical(amount);
        if (QueryRequirements.wouldDrop(core, "")
                || core.matches(".*(?:和|与|且|但|只|未|不|[，,、0-9]).*")) {
            return false;
        }
        return c.options().stream()
                .allMatch(o ->
                        model.metrics().stream()
                                .anyMatch(m ->
                                        m.name().equals(o.value())
                                                && unit.equals(canonical(m.unit()))));
    }

    private static ParseOutcome checkUnit(
            String message, ParseOutcome.Understood sorted, SemanticModel model) {
        var q = sorted.query();
        var wanted = UNIT.matcher(message);
        if (wanted.find() && q.derived().isEmpty() && !q.detailRows()) {
            if (separateUnits(message, q, model)) {
                return sorted;
            }
            for (var ref : q.metrics()) {
                if (ref.projection() != null) {
                    continue;
                }
                var metric = model.metric(ref.metric()).orElseThrow();
                var unit = metric.unit();
                String asked = wanted.group(1);
                if (!canonical(unit).equals(canonical(asked))) {
                    return clarify(
                            message, "当前指标的单位为「" + unit + "」，不能直接按「" + asked + "」回答，请确认指标和计量单位。");
                }
            }
        }
        return sorted;
    }

    /** 各分句分别点明量词时，各自绑定一个输出；没有逐项指定时整组按同一要求核对。 */
    private static boolean separateUnits(String text, SemanticQuery query, SemanticModel model) {
        String[] parts = text.split("[，,；;]", -1);
        if (parts.length < 2 || parts.length != query.metrics().size()) {
            return false;
        }
        for (int i = 0; i < parts.length; i++) {
            var ref = query.metrics().get(i);
            var metric = model.metric(ref.metric()).orElse(null);
            if (metric == null || metric.unit().isBlank() || ref.projection() != null) {
                return false;
            }
            String unit = canonical(metric.unit());
            String names = unit.equals("人民币") ? "(?:元|人民币|块钱)" : Pattern.quote(unit);
            if (!parts[i].matches(".*(?:多少|几)" + names + ".*")) {
                return false;
            }
        }
        return true;
    }

    /** 并列的普通指标按用户点名的顺序输出，后续“第二项”才与页面列顺序一致。 */
    static ParseOutcome.Understood metricOrder(
            String text, ParseOutcome.Understood parsed, SemanticModel model) {
        var q = parsed.query();
        if (q.metrics().size() < 2
                || !q.derived().isEmpty()
                || q.detailRows()
                || q.having() != null
                || !q.orderBy().isEmpty()
                || q.filters() != null
                || parsed.followUp() != null
                || !text.matches(".*(?:、|和|与|以及).*")) {
            return parsed;
        }
        var byPosition =
                new java.util.TreeMap<Integer, io.staffos.query.protocol.SemanticQuery.MetricRef>();
        for (var ref : q.metrics()) {
            var m = model.metric(ref.metric()).orElse(null);
            if (m == null || ref.projection() != null) {
                return parsed;
            }
            int pos = text.indexOf(m.name());
            if (pos < 0 || pos != text.lastIndexOf(m.name()) || byPosition.put(pos, ref) != null) {
                return parsed;
            }
        }
        var sorted = List.copyOf(byPosition.values());
        if (sorted.equals(q.metrics())) {
            return parsed;
        }
        var ordered =
                new io.staffos.query.protocol.SemanticQuery(
                        q.version(),
                        q.dataset(),
                        sorted,
                        q.derived(),
                        q.dimensions(),
                        q.filters(),
                        q.having(),
                        q.time(),
                        q.orderBy(),
                        q.limit(),
                        q.options());
        var hints = new java.util.ArrayList<String>();
        for (var ref : sorted) {
            hints.add("指标：" + model.metric(ref.metric()).orElseThrow().name());
        }
        parsed.frame().understood().stream().filter(h -> !h.startsWith("指标：")).forEach(hints::add);
        var frame = io.staffos.agent.nlq.QuestionFrame.fromQuery(ordered, hints);
        if (!frame.expresses(ordered)) {
            return parsed;
        }
        return new ParseOutcome.Understood(
                ordered, frame, parsed.source(), parsed.followUp(), parsed.engine());
    }

    private static String canonical(String unit) {
        return switch (unit) {
            case "千克", "kg" -> "公斤";
            case "公升", "L", "l" -> "升";
            case "m³", "m3" -> "立方米";
            case "㎡", "m²", "m2" -> "平方米";
            case "千米", "km" -> "公里";
            case "秒钟", "s" -> "秒";
            case "千瓦时", "kWh" -> "度";
            case "CNY", "RMB", "元" -> "人民币";
            case "USD" -> "美元";
            case "EUR" -> "欧元";
            default -> unit;
        };
    }

    private static ParseOutcome clarify(String message, String reason) {
        return new ParseOutcome.Clarify(reason, "append", message, List.of());
    }
}

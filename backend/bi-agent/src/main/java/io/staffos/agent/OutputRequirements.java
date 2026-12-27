package io.staffos.agent;

import io.staffos.agent.nlq.GroupingTerms;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.regex.Pattern;

/** 所有解析路径共享的执行前核对。明确要求的输出单位、排列方向不能在解析时消失。 */
final class OutputRequirements {
    private static final Pattern UNIT =
            Pattern.compile(
                    "(?:多少|几)\\s*(千克|公斤|毫克|克|吨|毫升|升|公升|立方米|立方|平方米|平方公里|公里|千米|厘米|毫米|米|小时|分钟|秒钟?|天|千瓦时|度|美元|欧元|人民币)[呢吗啊呀]?[。?？!！]?$");

    private OutputRequirements() {}

    static ParseOutcome check(String message, ParseOutcome outcome, SemanticModel model) {
        if (!(outcome instanceof ParseOutcome.Understood parsed)) {
            return outcome;
        }
        var sorted = DatasetPicker.ordered(message, parsed);
        var q = sorted.query();
        if (io.staffos.agent.nlq.SpokenScope.withinEachGroup(message)
                && q.derived().stream()
                        .anyMatch(d -> d.expr().stripLeading().matches("share\\s*[(].*"))) {
            return clarify(message, "需要按各组内部的总量计算占比，请确认分子条件和每组的分母。");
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
        var wanted = UNIT.matcher(message);
        if (wanted.find() && q.metrics().size() == 1 && q.derived().isEmpty() && !q.detailRows()) {
            var ref = q.metrics().getFirst();
            if (ref.projection() == null) {
                var metric = model.metric(ref.metric()).orElseThrow();
                var unit = metric.unit();
                String asked = wanted.group(1);
                if (!unit.isBlank() && !canonical(unit).equals(canonical(asked))) {
                    return clarify(
                            message, "当前指标的单位为「" + unit + "」，不能直接按「" + asked + "」回答，请确认指标和计量单位。");
                }
            }
        }
        return sorted;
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

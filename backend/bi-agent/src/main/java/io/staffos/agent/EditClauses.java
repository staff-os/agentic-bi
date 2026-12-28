package io.staffos.agent;

import io.staffos.agent.nlq.EditPeriod;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 先校验分句间的承接关系，明确替换目标后再拆为单一操作。 */
final class EditClauses {
    private static final Pattern SUBSTITUTE =
            Pattern.compile(
                    "^(?:再|改为|改成|换成)?按照?([^，,]{1,24}?)(?:分组|统计|拆分|汇总|计算|算)[，,]?(?:替换|换掉|取代|代替)(?:原来的?)?([^，,]{1,24}?)(?:的?分组|维度)?$");
    private static final Pattern NO_GROUP =
            Pattern.compile(
                    "^(?:不再|不用|不要|取消|去掉|不)按([^，,]{1,24}?)(?:的?分组|拆分|汇总)?(?:了)?(?:[，,](?:合起来|合并|统一|一起)(?:计算|算|取|求)(平均值?|均值))?$");
    private static final Pattern SWAP_GROUP =
            Pattern.compile(
                    "^(?:把|将)?([^，,]{1,24}?)(?:的?分组)?(?:换成|换为|替换为|改为|改成)([^，,]{1,24}?)的?分组$");
    private static final Pattern KEEP_GROUP =
            Pattern.compile("^(?:只|仅)(?:留|保留|留下)([^，,]{1,24}?)的?分组$");
    private static final Pattern TOTAL =
            Pattern.compile(
                    "^(?:不再?|取消|去掉)(?:分组|拆分)[，,]?(?:算|求|给|查|看|统计|显示|列出)(?:一?个|一下)?(?:总计|合计|总数|总和)$");
    private static final Pattern REPEAT_RANK =
            Pattern.compile(
                    "^(?:改为|改成|改看|换成|取|只看|只留)(最[高低多少大小])的?("
                            + EditPeriod.NUMBER
                            + ")(?:条|行|名|项|个)?[，,](最?[高低多少大小])的?(?:在前|排前面|排在前面)$");
    private static final Pattern DATE_METRIC =
            Pattern.compile("^(?:改为|改看|看|换成|改成|改到|切换到)(.{1,22}?)的(.{2,25})$");
    private static final Pattern RESET =
            Pattern.compile(
                    "^(?:恢复|恢复到|改看|换成)(.{1,18}?)(?:全部|所有)(.{1,20}?)的?(?:合计数?|总数|总和|总计)[，,](?:不分组|合起来|不再拆分)$");

    private EditClauses() {}

    static boolean command(String text) {
        return SUBSTITUTE.matcher(text).matches()
                || NO_GROUP.matcher(text).matches()
                || REPEAT_RANK.matcher(text).matches()
                || RESET.matcher(text).matches()
                || text.matches("^(?:不分组|不拆分|不再细分|取消分组)了?$")
                || period(text) != null
                || TOTAL.matcher(text).matches()
                || text.matches("^(?:增加|追加).{1,24}分组$")
                || text.matches(
                        "^(?:再增加|新增|只按|只统计|只查|再去掉|再剔除|再移除|再删除).{1,24}(?:分组|拆分|分别列出|汇总)?(?:[，,].+)?$");
    }

    static @Nullable String period(String text) {
        String date =
                text.replaceFirst("^(?:还是|仍然|现在|那就)?(?:再看|看|统计|换到|查|算|改看|切换到)", "")
                        .replaceFirst("(?:的|是多少|怎么样|怎样|呢|的数据)$", "");
        return !text.equals(date) && EditPeriod.command(date) ? date : null;
    }

    static @Nullable String expand(
            String text, SemanticQuery base, EditMembers members, boolean average) {
        var keep = KEEP_GROUP.matcher(text);
        if (keep.matches()) {
            var target = members.dimension(keep.group(1));
            return target != null
                            && base.dimensions().stream()
                                    .anyMatch(g -> g.dimension().equals(target.key()))
                    ? "只按" + target.name() + "分组"
                    : null;
        }
        if (TOTAL.matcher(text).matches()) {
            return canTotal(base, members.model()) ? "取消分组" : null;
        }
        var replace = SUBSTITUTE.matcher(text);
        var swap = SWAP_GROUP.matcher(text);
        boolean direct = swap.matches();
        if (direct || replace.matches()) {
            var old = members.dimension(direct ? swap.group(1) : replace.group(2));
            var next = members.dimension(direct ? swap.group(2) : replace.group(1));
            if (old == null
                    || next == null
                    || base.dimensions().stream().noneMatch(g -> g.dimension().equals(old.key()))) {
                return null;
            }
            return old.name() + "换成" + next.name();
        }
        return continuation(text, base, members, average);
    }

    private static @Nullable String continuation(
            String text, SemanticQuery base, EditMembers members, boolean average) {
        var remove = NO_GROUP.matcher(text);
        if (remove.matches()) {
            var old = members.dimension(remove.group(1));
            if (old == null
                    || base.dimensions().stream().noneMatch(g -> g.dimension().equals(old.key()))) {
                return null;
            }
            if (remove.group(2) != null && (base.dimensions().size() != 1 || !average)) {
                return null;
            }
            return base.dimensions().size() == 1 ? "取消分组" : "移除分组" + old.name();
        }
        var order = REPEAT_RANK.matcher(text);
        if (order.matches()) {
            String direction = order.group(1).substring(1);
            if (!order.group(3).endsWith(direction)) {
                return null;
            }
            String side = direction.matches("多|高|大") ? "最高" : "最低";
            return "只看" + side + "的" + order.group(2) + "个";
        }
        return periodWithScope(text, base, members, average);
    }

    private static boolean canTotal(SemanticQuery base, SemanticModel model) {
        var time = base.time();
        if (!EditLanguage.replaceable(base)
                || base.metrics().size() != 1
                || time == null
                || time.grain() != null) {
            return false;
        }
        var metric = model.metric(base.metrics().getFirst().metric()).orElseThrow();
        var c = model.caliber(metric.defaultCaliber()).orElseThrow();
        var agg = c.aggregation();
        return agg != null
                && c.additivity() == Enums.Additivity.ADDITIVE
                && (agg.fn() == Enums.AggFunction.COUNT || agg.fn() == Enums.AggFunction.SUM);
    }

    private static @Nullable String periodWithScope(
            String text, SemanticQuery base, EditMembers members, boolean average) {
        var reset = RESET.matcher(text);
        if (reset.matches()) {
            var key = members.dimension(reset.group(2));
            if (key == null
                    || !EditPeriod.command(reset.group(1))
                    || average
                    || base.dimensions().size() != 1
                    || !base.dimensions().getFirst().dimension().equals(key.key())
                    || base.filters() == null) {
                return null;
            }
            return reset.group(1) + "，取消" + key.name() + "筛选，取消分组";
        }
        var pair = DATE_METRIC.matcher(text);
        if (pair.matches() && EditPeriod.command(pair.group(1))) {
            return pair.group(1) + "，指标改为" + pair.group(2);
        }
        return text;
    }

    static List<Metric> named(String term, List<Metric> visible, SemanticModel model) {
        var exact =
                visible.stream()
                        .filter(m ->
                                m.name().equalsIgnoreCase(term)
                                        || m.synonyms().stream().anyMatch(term::equalsIgnoreCase))
                        .toList();
        if (!exact.isEmpty()) {
            return exact;
        }
        String name = term.replaceFirst("的?(?:合计|合计数|总计|总和)$", "");
        return visible.stream()
                .filter(m -> {
                    var c = model.caliber(m.defaultCaliber()).orElseThrow();
                    var agg = c.aggregation();
                    if (agg == null || c.additivity() != Enums.Additivity.ADDITIVE) {
                        return false;
                    }
                    if (!term.equals(name)
                            && (m.name().equals(name) || m.synonyms().contains(name))) {
                        return agg.fn() == Enums.AggFunction.COUNT
                                || agg.fn() == Enums.AggFunction.SUM;
                    }
                    return agg.fn() == Enums.AggFunction.COUNT
                            && !m.unit().isBlank()
                            && name.equals(m.unit() + "数")
                            && m.name().endsWith(name)
                            && c.filters().isEmpty();
                })
                .toList();
    }
}

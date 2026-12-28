package io.staffos.agent.nlq;

import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 以日期、句法连接词和准确的目录词作为边界。值域查到一个子串并不能证明用户说的是这个成员。 */
final class RequestedMember {
    private static final String NUMBER = "[0-9一二两三四五六七八九十]{1,4}";
    private static final Pattern PREFIX =
            Pattern.compile(
                    "^(?:请问|请|帮我|帮忙|给我|查询|查一?下|查看|计算|统计|限定|列出|显示|展示|列示|找出|找一下|由于|因为|因|(?:仅仅?|只|单)(?:统计|计算|限定|保留|留下|取|查|列|看|算|留|要|显示)|(?:改|换)(?:查|看|为|成|至|到|用)|筛选|来自|属于|包括|不包括|不含|包含|排除|除了?|剔除|去掉|不看|不是|非|汇总|看看|查|看|求|在|由|的|把|为|是|对|按|以及|或者|并且|同时|和|及|跟|与|或|且|给|换成|改成|改为|换为|换到|增加|再加上|再加|其他|其中|所有|全部|各个?|每个?|上周末|(?:上上?|这|本|下)个?(?:周|月份?|季度|年)|昨天|昨日|今天|当前|今年|去年|近"
                            + NUMBER
                            + "天|(?:过去|最近)"
                            + NUMBER
                            + "天|"
                            + NUMBER
                            + "(?:月份?|[年日号])|月份|[，,；;：:。、!?？！=《（(])");
    private static final Pattern WORD = Pattern.compile("[\\p{IsHan}a-zA-Z0-9_\\-]{1,24}$");
    private static final Pattern JOIN =
            Pattern.compile(
                    "(?:或者|以及|并且|当中|其中|之中|里面|之内|的|在|与|和|且|或|来自|属于|及|等于|是|为|按|从|，|,|、|；|;|：|:|=)$");

    private RequestedMember() {}

    static @Nullable String longer(
            String text,
            String member,
            Dimension dimension,
            SemanticQuery query,
            SemanticModel model) {
        if (member.length() < 2 || text.length() > 512) {
            return null;
        }
        int at = text.indexOf(member);
        if (at <= 0 || text.indexOf(member, at + member.length()) >= 0) {
            return null;
        }
        String before = text.substring(0, at);
        String after = text.substring(at + member.length());
        if (JOIN.matcher(before).find() || before.endsWith(dimension.name())) {
            return null;
        }
        var names = known(query, model);
        // 业务名词可直接紧贴指标。准确的目录词同样能界定右端，不需要依赖分隔符。
        if (!after.matches("^(?:的|[，,、；;。？?]|和|与|或|以及|跟|$).*")
                && names.stream().noneMatch(after::startsWith)) {
            return null;
        }
        if (names.stream().anyMatch(before::endsWith)) {
            return null;
        }
        var part = WORD.matcher(before);
        if (!part.find()) {
            return null;
        }
        String rest = part.group();
        for (int i = 0; i < 12 && !rest.isEmpty(); i++) {
            var prefix = PREFIX.matcher(rest);
            if (prefix.find()) {
                rest = rest.substring(prefix.end());
                continue;
            }
            String current = rest;
            var hit =
                    names.stream()
                            .filter(current::startsWith)
                            .max(java.util.Comparator.comparingInt(String::length))
                            .orElse(null);
            if (hit == null) {
                break;
            }
            rest = rest.substring(hit.length());
        }
        if (rest.isEmpty()
                || measured(rest, query, model)
                || rest.length() > 10
                || rest.matches(
                        ".*(?:上旬|中旬|下旬|前|最后|第|大于|小于|超过|不超过|不多于|至少|至多|高于|低于|不低于|不高于|趋势|平均|汇总|合计|分组|分别|拆分|每天|周末|工作日|其中|除了|其他|其余|对此|只要|相同|只保留|从|合并|合起来|加上|扣除|筛掉|剔除|合计|明细|排名|占|比|[0-9]天).*")) {
            return null;
        }
        String full = rest + member;
        if (dimension.normalize(full).equals(member)) {
            return null;
        }
        return full;
    }

    private static boolean measured(String prefix, SemanticQuery query, SemanticModel model) {
        for (var ref : query.metrics()) {
            var m = model.metric(ref.metric()).orElse(null);
            if (m == null) {
                continue;
            }
            String unit = SpokenMetrics.unit(m);
            if (!unit.isBlank() && prefix.matches(".*(?:几|多少)" + Pattern.quote(unit))) {
                return true;
            }
            String action = m.name().replaceFirst("(?:费用|成本|开销|金额|次数|数量|用量|支出|费)$", "");
            if (action.length() >= 2 && prefix.equals(action) && !action.equals(m.name())) {
                return true;
            }
        }
        return false;
    }

    /** 范围介词必须接在可核实的目录名词之后。单独一个方位字仍可能是新名称的一部分。 */
    private static void includeScope(List<String> words, String label) {
        if (label.length() >= 2) {
            words.add(label + "里");
            words.add(label + "中");
            words.add(label + "内");
        }
    }

    private static List<String> known(SemanticQuery query, SemanticModel model) {
        var words = new ArrayList<String>();
        for (var ref : query.metrics()) {
            model.metric(ref.metric())
                    .ifPresent(m -> {
                        words.add(m.name());
                        words.addAll(m.synonyms());
                        String noun = m.name().replaceFirst("(?:数量|数)$", "");
                        if (!noun.equals(m.name())) {
                            includeScope(words, noun);
                        }
                    });
            for (var key : model.datasetsOf(ref.metric())) {
                model.dataset(key)
                        .ifPresent(ds -> {
                            words.add(ds.name());
                            includeScope(words, ds.name());
                        });
            }
        }
        for (var ref : query.dimensions()) {
            model.dimension(ref.dimension())
                    .ifPresent(d -> {
                        words.add(d.name());
                        words.addAll(d.synonyms());
                    });
        }
        var predicate = query.filters();
        if (predicate != null) {
            for (var f : predicate.leaves()) {
                var d = model.dimension(f.field()).orElse(null);
                if (d == null) {
                    continue;
                }
                words.add(d.name());
                includeScope(words, d.name());
                words.addAll(d.synonyms());
                var v = f.value();
                if (v instanceof String value) {
                    String subject =
                            d.name().replaceFirst("(?:等级|级别|类别|名称|类型|归属|状态|分类|编号|代码)$", "");
                    if (subject.length() >= 2 && !subject.equals(d.name())) {
                        words.add(value + subject);
                        words.add(d.text(value) + subject);
                    }
                    words.add(value);
                    words.add(d.text(value));
                } else if (v instanceof List<?> items) {
                    for (Object item : items) {
                        if (item instanceof String value) {
                            words.add(value);
                            words.add(d.text(value));
                        }
                    }
                }
            }
        }
        return words.stream().filter(w -> w.length() >= 2).distinct().toList();
    }
}

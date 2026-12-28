package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Metric;
import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 分组、度量、顺序和名次都要有明确归属。顺序只取当前度量的实际输出列。 */
record GroupRequest(CatalogRequest request) {
    private static final String NUM = "(?:[1-9][0-9]?|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    private static final Pattern ORDER =
            Pattern.compile(
                    "(?:从|由)?(?:低到高|高到低|多到少|少到多|大到小|小到大|短到长|长到短|快到慢|慢到快|[低高大小多少长短快慢]排到[低高大小多少长短快慢])|升序|降序");
    private static final Pattern HAVING =
            Pattern.compile(
                    "^(.{2,32}?)(?:合计|总和|总额|总量)(超过|大于|少于|不到|小于|高于|低于|至少|不低于|不超过|大于等于|小于等于)(-?[0-9]{1,12}(?:\\.[0-9]{1,6})?)([^，,]{0,6}?)的(.{1,24}?)(?:有哪些|是哪些|名称)?(?:[，,]?(?:请)?(?:显示|列出|展示|和|与)(.+))?$");
    private static final Pattern LIMITED =
            Pattern.compile(
                    "^(.{2,32}?)(最高|最低|最多|最少|最长|最短)的?("
                            + NUM
                            + ")"
                            + SpokenMembers.CLASSIFIER
                            + "(.{1,16})$");
    private static final Pattern EXTREME =
            Pattern.compile(
                    "^(.{2,32}?)(最高|最低|最多|最少|最长|最短)的?(?:是|为)?(?:哪个|哪家|哪位|哪一[个家种条])(.{1,16})$");
    private static final Pattern FIRST =
            Pattern.compile(
                    "[？?，,](?:仅|只)(?:给|要|看|取|保留|展示|显示|列出)(?:第[一1]名|最[多高]的一个|[一1](?:个|处|位|条|家|名|项|种))$");
    private static final Pattern TWO =
            Pattern.compile(
                    "^(?:各个?|每个?|按照?)?(.{1,20}?)(?:按照?|再按|细分到|和|与|、)(.{1,20}?)(?:分别|联合|共同|一起)?(?:列出各组|拆分|分组|细分|统计|汇总|列出|求|看)[，,]?(?:分别|再)?(?:统计|汇总|看|列出)?(.{2,36})$");

    ParseOutcome.@Nullable Understood read(String text) {
        var joint = TWO.matcher(text.replaceFirst("^分别", ""));
        if (joint.matches()) {
            var first = request.dimension(joint.group(1));
            var second = request.dimension(joint.group(2));
            var amount = request.measure(joint.group(3));
            if (first != null && second != null && !first.equals(second) && amount != null) {
                return request.answer(amount, null, List.of(first, second), null, null, null);
            }
        }
        var threshold = HAVING.matcher(text);
        if (threshold.matches()) {
            return having(threshold);
        }
        if (text.matches(".*(?:最高|最低|最多|最少|最长|最短|第一名|第1名).*")) {
            var result = rank(text);
            if (result != null) {
                return result;
            }
        }
        var first = FIRST.matcher(text);
        if (first.find()) {
            var body = first.replaceFirst("");
            var grouped = ordered(body);
            if (grouped != null) {
                var q = grouped.query();
                if (q.dimensions().size() == 1 && q.metrics().size() == 1 && q.filters() == null) {
                    var dim =
                            request.source()
                                    .model()
                                    .dimension(q.dimensions().getFirst().dimension())
                                    .orElseThrow();
                    var metric =
                            request.source()
                                    .model()
                                    .metric(q.metrics().getFirst().metric())
                                    .orElseThrow();
                    return request.answer(
                            metric,
                            null,
                            List.of(dim),
                            null,
                            q.orderBy().isEmpty() || q.orderBy().getFirst().desc(),
                            1);
                }
            }
        }
        return ordered(text);
    }

    private ParseOutcome.@Nullable Understood having(java.util.regex.Matcher m) {
        var amount = request.measure(m.group(1));
        var dim = request.dimension(m.group(5));
        if (amount == null
                || dim == null
                || !request.additive(amount)
                || !m.group(4).isBlank() && !m.group(4).equals(SpokenMetrics.unit(amount))) {
            return null;
        }
        if (m.group(6) != null) {
            String repeated = m.group(6).replaceFirst("^对应的?", "");
            repeated = repeated.replaceFirst("^" + Pattern.quote(dim.name()) + "[和与、]", "");
            if (!repeated.matches("合计|总和|总量|总额") && !amount.equals(request.measure(repeated))) {
                return null;
            }
        }
        var condition =
                FilterNode.leaf(
                        amount.key(),
                        RecordPredicate.operator(m.group(2)),
                        new BigDecimal(m.group(3)));
        return request.answer(amount, null, List.of(dim), condition, null, null);
    }

    private ParseOutcome.@Nullable Understood rank(String text) {
        var listed =
                Pattern.compile(
                                "^(.{1,32}?)排?前("
                                        + NUM
                                        + ")名?(?:的)?(?:是)?哪("
                                        + NUM
                                        + ")"
                                        + SpokenMembers.CLASSIFIER
                                        + "(.{1,16})$")
                        .matcher(text);
        if (listed.matches()
                && TimePhrases.number(listed.group(2)) == TimePhrases.number(listed.group(3))) {
            return top(listed.group(1), listed.group(4), "最高", TimePhrases.number(listed.group(2)));
        }
        var extreme = EXTREME.matcher(text);
        if (extreme.matches()) {
            return top(extreme.group(1), extreme.group(3), extreme.group(2), 1);
        }
        var limited = LIMITED.matcher(text);
        if (limited.matches()) {
            return top(
                    limited.group(1),
                    limited.group(4),
                    limited.group(2),
                    TimePhrases.number(limited.group(3)));
        }
        var first = FIRST.matcher(text);
        boolean force = first.find();
        if (force) {
            var single =
                    Pattern.compile("^(.{2,32}?)(最高|最低|最多|最少|最长|最短)的(.{1,20})$")
                            .matcher(first.replaceFirst(""));
            if (single.matches()) {
                return top(single.group(1), single.group(3), single.group(2), 1);
            }
        }
        String body = first.replaceFirst("").replaceFirst("^哪些", "").replaceFirst("^按照?", "");
        for (var d : request.source().dimensions()) {
            var direct =
                    Pattern.compile(
                                    "^哪(?:("
                                            + NUM
                                            + ")"
                                            + SpokenMembers.CLASSIFIER
                                            + "|个|家|位|一[个家位条])"
                                            + Pattern.quote(d.name())
                                            + "的?(.{2,32}?)(最高|最低|最多|最少|最长|最短)$")
                            .matcher(text);
            if (direct.matches()) {
                int limit = direct.group(1) == null ? 1 : TimePhrases.number(direct.group(1));
                return top(direct.group(2), d.name(), direct.group(3), limit);
            }
            if (force && body.startsWith(d.name())) {
                var tail =
                        Pattern.compile("^(?:的|收的|汇总|统计|分组)?(.{2,32}?)(最高|最低|最多|最少|最长|最短)$")
                                .matcher(body.substring(d.name().length()));
                if (tail.matches()) {
                    return top(tail.group(1), d.name(), tail.group(2), 1);
                }
            }
        }
        return null;
    }

    private ParseOutcome.@Nullable Understood top(
            String term, String group, String adjective, int n) {
        var metric = request.measure(term);
        var d = request.dimension(group);
        if (metric == null || d == null || n < 1 || n > 100) {
            return null;
        }
        if (adjective.matches("最[长短]") && !duration(metric)) {
            return null;
        }
        return request.answer(metric, null, List.of(d), null, adjective.matches("最[高多长]"), n);
    }

    private ParseOutcome.@Nullable Understood ordered(String text) {
        var matcher = ORDER.matcher(text);
        Boolean desc = null;
        boolean speed = false;
        if (matcher.find()) {
            var order = matcher.group().replaceFirst("^(从|由)", "").replace("排到", "到");
            if (!order.matches("升序|降序|低到高|高到低|多到少|少到多|大到小|小到大|短到长|长到短|快到慢|慢到快")) {
                return null;
            }
            speed = order.matches(".*[快慢长短].*");
            desc = order.matches("降序|高到低|大到小|多到少|长到短|慢到快");
            text =
                    matcher.replaceFirst("")
                            .replaceFirst("[，,]?(?:(?:显示|列出|展示)全部|全部(?:显示|列出|展示)|不限条数|不截断)$", "");
            text = text.replaceFirst("(?:排序|排列|排|列出|展示)$", "");
        }
        for (var d : request.source().dimensions()) {
            String name = Pattern.quote(d.name());
            var front =
                    Pattern.compile(
                                    "^(?:列出|展示|显示)?(?:所有|各个?|每个?|按照?|全部)"
                                            + name
                                            + "(?:分别|各自)?(?:的|分组|细分|分|拆分|列出|汇总|统计)?[，,]?(?:统计|汇总|列出|求|按|展示|看)?(.{2,50})$")
                            .matcher(text);
            if (desc != null && !front.matches()) {
                front = Pattern.compile("^" + name + "(?:按照?|依照)(.{2,50})$").matcher(text);
            }
            if (!front.matches()) {
                continue;
            }
            var metric = orderedMetric(front.group(1), desc != null);
            if (metric == null || speed && !duration(metric)) {
                return null;
            }
            return request.answer(metric, null, List.of(d), null, desc, null);
        }
        return null;
    }

    private @Nullable Metric orderedMetric(String body, boolean ordered) {
        String term = body.replaceFirst("^(?:所有|各个?|每个?)", "");
        var metric = request.measure(term);
        if (metric != null) {
            return metric;
        }
        var count = request.source().count();
        if (count != null
                && !count.unit().isBlank()
                && term.matches(
                        Pattern.quote(count.name())
                                + "(?:分别)?(?:是|有)?(?:几|多少)"
                                + Pattern.quote(count.unit()))) {
            return count;
        }
        if (ordered && term.endsWith("按金额")) {
            var m = request.measure(term.substring(0, term.length() - 3));
            if (m != null && SpokenMetrics.unit(m).equals("元")) {
                return m;
            }
        }
        return null;
    }

    private static boolean duration(Metric m) {
        return m.unit().matches("小时|分钟|天|秒|毫秒|分钟数");
    }
}

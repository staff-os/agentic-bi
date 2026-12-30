package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Metric;
import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 分组、度量、顺序和名次都要有明确归属。顺序只取当前度量的实际输出列。 */
record GroupRequest(CatalogRequest request) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final String NUM = "(?:[1-9][0-9]?|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    private static final Pattern ORDER =
            Pattern.compile(
                    LEXICON.expand(
                            "(?:从|由)?(?:{{group.direction}}|[低高大小多少长短快慢]排到[低高大小多少长短快慢])|升序|降序"));
    private static final Pattern HAVING =
            Pattern.compile(
                    LEXICON.expand(
                            "^(.{2,32}?)(?:合计|总和|总额|总量)({{threshold.comparator}})(-?[0-9]{1,12}(?:\\.[0-9]{1,6})?)([^，,]{0,6}?)的(.{1,24}?)(?:有哪些|是哪些|名称)?(?:[，,]?(?:请)?(?:显示|列出|展示|和|与)(.+))?$"));
    private static final Pattern LIMITED =
            Pattern.compile(
                    LEXICON.expand("^(.{2,32}?)({{group.limit}})的?(")
                            + NUM
                            + ")"
                            + SpokenMembers.CLASSIFIER
                            + "(.{1,16})$");
    private static final Pattern EXTREME =
            Pattern.compile(
                    LEXICON.expand(
                            "^(.{2,32}?)({{group.limit}})的?(?:是|为)?(?:哪个|哪家|哪位|哪一[个家种条])(.{1,16})$"));
    private static final Pattern FIRST =
            Pattern.compile(
                    LEXICON.expand(
                            "[？?，,](?:仅|只)(?:{{group.return}})(?:第[一1]名|最[多高]的一个|[一1](?:{{group.counter}}))$"));
    private static final Pattern TAKE =
            Pattern.compile(
                    LEXICON.expand("[，,](?:仅|只)?(?:{{group.return}})前(")
                            + NUM
                            + ")"
                            + SpokenMembers.CLASSIFIER
                            + "?$");
    private static final Pattern TWO =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:各个?|每个?|按照?)?(.{1,20}?)(?:按照?|再按|细分到|和|与|、)(.{1,20}?)(?:分别|联合|共同|一起)?(?:{{group.display}})[，,]?(?:分别|再)?(?:统计|汇总|看|列出)?(.{2,36})$"));

    ParseOutcome.@Nullable Understood read(String text) {
        var suffix =
                Pattern.compile("^(.{1,42}?)的(.{2,32}?)按照?(.{1,24}?)(?:分组|拆分|细分|分别汇总)$")
                        .matcher(text);
        if (suffix.matches()) {
            var metric = request.measure(suffix.group(2));
            var dimension = request.dimension(suffix.group(3));
            if (metric == null || dimension == null || !request.additive(metric)) {
                return null;
            }
            var filter = request.selection(suffix.group(1));
            return filter == null
                    ? null
                    : request.answer(metric, filter, List.of(dimension), null, null, null);
        }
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
        if (text.matches(LEXICON.expand(".*(?:{{group.extreme}}).*"))) {
            var result = rank(text);
            if (result != null) {
                return result;
            }
        }
        return limitedOrder(text);
    }

    private ParseOutcome.@Nullable Understood limitedOrder(String text) {
        var take = TAKE.matcher(text);
        var first = FIRST.matcher(text);
        boolean limited = take.find();
        if (limited || first.find()) {
            int count = limited ? TimePhrases.number(take.group(1)) : 1;
            var body = text.substring(0, limited ? take.start() : first.start());
            var grouped = ordered(body);
            if (grouped != null) {
                var q = grouped.query();
                if (q.dimensions().size() == 1
                        && q.metrics().size() == 1
                        && q.filters() == null
                        && (!limited || !q.orderBy().isEmpty())) {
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
                            count);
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
                    Pattern.compile(LEXICON.expand("^(.{2,32}?)({{group.limit}})的(.{1,20})$"))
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
                                            + LEXICON.expand("的?(.{2,32}?)({{group.limit}})$"))
                            .matcher(text);
            if (direct.matches()) {
                int limit = direct.group(1) == null ? 1 : TimePhrases.number(direct.group(1));
                return top(direct.group(2), d.name(), direct.group(3), limit);
            }
            if (force && body.startsWith(d.name())) {
                var tail =
                        Pattern.compile(
                                        LEXICON.expand(
                                                "^(?:的|收的|汇总|统计|分组)?(.{2,32}?)({{group.limit}})$"))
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
            if (!order.matches(LEXICON.alternatives("group.sort"))) {
                return null;
            }
            speed = order.matches(".*[快慢长短].*");
            desc = order.matches(LEXICON.alternatives("group.desc"));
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
                                            + LEXICON.expand(
                                                    "(?:分别|各自)?(?:{{group.suffix}})?[，,]?(?:{{group.verb}})?(.{2,50})$"))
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
        return m.unit().matches(LEXICON.alternatives("group.duration"));
    }
}

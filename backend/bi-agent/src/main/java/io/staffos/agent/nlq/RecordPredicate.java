package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Metric;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 先识别明确的计数对象，再把行门槛绑定到原列。闭区间、开区间和布尔连接分别保留。 */
record RecordPredicate(CatalogRequest request) {
    private static final Vocabulary LEXICON = Vocabulary.of("requirements");

    private static final String N = "(-?[0-9]{1,12}(?:\\.[0-9]{1,6})?)";
    private static final String U = "([\\p{IsHan}a-zA-Z%]{0,7}?)";
    private static final String OP = LEXICON.expand("({{row.compare}}|<=|>=|=|>|<)");
    private static final Pattern BETWEEN =
            Pattern.compile(
                    "^(.{1,32}?)(?:介于|处于|在|为)" + N + U + "(?:至|到|和|与|~|～)" + N + U + "(?:之间)?$");
    private static final Pattern TEST = Pattern.compile("^(.{0,32}?)" + OP + N + U + "$");
    private static final Pattern COUNT =
            Pattern.compile("^(.+?)的(.{1,18}?)(?:一共|共|总共)?有?(?:几|多少)(.{1,4})$");
    private static final Pattern EDGE =
            Pattern.compile(
                    "[，,]?(?:包含?(?:这)?两(?:端|个端点|个金额)|含两(?:端|个端点)|含首尾|两(?:端|个端点)(?:都算|均包含)|包括端点|包含上下限)$");
    private static final Pattern SEGMENT = Pattern.compile(LEXICON.expand("(?:{{row.joiner}})"));
    private static final Pattern LOGICAL = Pattern.compile("^(.+?)(或者|或|且|并且)(.+)$");

    /** 先筛原始记录再求另一列的总量。数值大小须明确作用于单行，不能把汇总门槛下推。 */
    ParseOutcome.@Nullable Understood total(String body) {
        int split = body.lastIndexOf('的');
        if (split < 2 || split == body.length() - 1) {
            return null;
        }
        String output = body.substring(split + 1).strip();
        if (!output.matches(LEXICON.expand(".*(?:{{row.sum}}).*"))) {
            return null;
        }
        String before = body.substring(0, split);
        var metric = request.measure(output.replaceFirst("(?:共有|总共有|一共有)(?=多少|几)", ""));
        if (metric == null || !request.additive(metric) || !request.source().plainSum(metric)) {
            return null;
        }
        var condition = single(before);
        if (condition == null) {
            condition = scoped(before);
        }
        return condition == null
                ? null
                : request.answer(metric, condition, List.of(), null, null, null);
    }

    private @Nullable FilterNode single(String before) {
        String term = before.replaceFirst(LEXICON.expand("^(?:{{row.record}})(?:记录)?"), "").strip();
        if (term.equals(before.strip()) && SpokenObservation.condition(term) == null) {
            return null;
        }
        var condition = parse(term);
        if (condition == null || !condition.isLeaf()) {
            return null;
        }
        return condition;
    }

    /** 明确范围词与原列条件必须分别命中。成员名包含方位词时尝试每个切分，不能自行选择。 */
    private @Nullable FilterNode scoped(String before) {
        var separator = Pattern.compile(LEXICON.alternatives("row.within")).matcher(before);
        FilterNode found = null;
        while (separator.find()) {
            if (separator.start() == 0) {
                continue;
            }
            var row = single(before.substring(separator.end()));
            if (row == null) {
                continue;
            }
            var member = request.selection(before.substring(0, separator.start()));
            if (member != null) {
                if (found != null) {
                    return null;
                }
                found = FilterNode.and(List.of(member, row));
            }
        }
        return found;
    }

    ParseOutcome.@Nullable Understood read(String text, Metric count) {
        var source = request.source();
        var limits =
                new SpokenRowLimits(source.ds(), source.scope(), source.model(), source.metrics());
        if (!limits.recordKey(count)) {
            return null;
        }
        var raw = condition(text, count, limits);
        if (raw == null) {
            return null;
        }
        var predicate = parse(raw);
        if (text.matches(".*(?:同一|相同).+只算一次$")) {
            var id =
                    request.source()
                            .model()
                            .caliber(count.defaultCaliber())
                            .orElseThrow()
                            .aggregation();
            if (id == null) {
                return null;
            }
            var distinct =
                    source.metrics().stream()
                            .filter(m -> {
                                var c = source.model().caliber(m.defaultCaliber()).orElseThrow();
                                var agg = c.aggregation();
                                return agg != null
                                        && agg.fn()
                                                == io.staffos.semantic.model.Enums.AggFunction
                                                        .COUNT_DISTINCT
                                        && c.filters().isEmpty()
                                        && agg.field().equals(id.field())
                                        && java.util.Objects.equals(
                                                c.timeField(), source.ds().timeField());
                            })
                            .toList();
            if (distinct.size() != 1) {
                return null;
            }
            return predicate == null
                    ? null
                    : request.answer(distinct.getFirst(), predicate, List.of(), null, null, null);
        }
        return predicate == null
                ? null
                : request.answer(count, predicate, List.of(), null, null, null);
    }

    private @Nullable String condition(String text, Metric count, SpokenRowLimits limits) {
        String body =
                EDGE.matcher(text)
                        .replaceFirst("")
                        .replaceFirst("[，,]?(?:相同|同一)" + Pattern.quote(count.unit()) + "只算一次$", "");
        String target = count.name();
        if (target.length() >= 2 && body.endsWith("的" + target)) {
            return body.substring(0, body.length() - target.length() - 1);
        }
        var end = COUNT.matcher(body);
        if (end.matches() && limits.matchesObject(count, end.group(2), end.group(3))) {
            return end.group(1);
        }
        var noun = target.replaceFirst("(?:数量|数)$", "");
        if (noun.length() < 2 || count.unit().isBlank()) {
            return null;
        }
        String obj = Pattern.quote(noun);
        String unit = Pattern.quote(count.unit());
        String classifier = count.unit().equals("单") ? "(?:张|单)?" : unit + "?";
        String value = body.replaceFirst("^有?(?:几|多少)" + classifier + obj + "的?", "");
        if (!value.equals(body)) {
            var reversed = Pattern.compile("^((?:没|未|没有|已|有)(?:填写?|登记|记录))(.+)$").matcher(value);
            if (reversed.matches()) {
                String check = reversed.group(1);
                return reversed.group(2)
                        + (check.startsWith("有") || check.startsWith("已") ? "有值" : "为空");
            }
            return value;
        }
        var suffixed =
                Pattern.compile("^(.+?)(?:的|[，,])(?:这样)?的?(?:有)?(?:多少|几)" + classifier + obj + "$")
                        .matcher(body);
        if (suffixed.matches()) {
            return suffixed.group(1);
        }
        var suffix =
                Pattern.compile(
                                "^(.+?)的?"
                                        + obj
                                        + "有?(?:几|多少)"
                                        + (count.unit().equals("单") ? "(?:张|单)" : unit)
                                        + "$")
                        .matcher(body);
        return suffix.matches() ? suffix.group(1) : null;
    }

    private @Nullable FilterNode parse(String condition) {
        String body = condition.replaceFirst("[，,](?:这样|这类|这种)$", "");
        body = EDGE.matcher(body).replaceFirst("").replaceFirst("[，,]$", "");
        var range = BETWEEN.matcher(body);
        if (range.matches()) {
            return range(range);
        }
        var absent = SpokenObservation.condition(body);
        if (absent != null) {
            var f = field(absent.field(), absent.unit());
            return f == null ? null : absent.predicate(f.field().key());
        }
        var parts = SEGMENT.split(body, -1);
        if (parts.length <= 3) {
            var numbers = comparisons(parts);
            if (numbers != null) {
                return numbers;
            }
        }
        var either = LOGICAL.matcher(body);
        if (!either.matches()) {
            return null;
        }
        String left = either.group(1).replaceFirst("^只要是|^是", "");
        String right = either.group(3).replaceFirst("^是", "");
        var a = request.selection(left);
        var b = request.selection(right);
        if (a == null || b == null || a.equals(b)) {
            return null;
        }
        return either.group(2).contains("或")
                ? FilterNode.or(List.of(a, b))
                : FilterNode.and(List.of(a, b));
    }

    private @Nullable FilterNode range(java.util.regex.Matcher range) {
        String first = range.group(3);
        String last = range.group(5);
        var f = field(range.group(1), first.isBlank() ? last : first);
        if (f == null
                || !first.isBlank() && !last.isBlank() && field(range.group(1), last) == null) {
            return null;
        }
        var low = new BigDecimal(range.group(2));
        var high = new BigDecimal(range.group(4));
        if (low.compareTo(high) > 0) {
            return null;
        }
        return FilterNode.and(
                List.of(
                        FilterNode.leaf(f.field().key(), "gte", low),
                        FilterNode.leaf(f.field().key(), "lte", high)));
    }

    private @Nullable FilterNode comparisons(String[] parts) {
        List<FilterNode> leaves = new ArrayList<>();
        String name = "";
        for (String part : parts) {
            var match = TEST.matcher(part);
            if (!match.matches()) {
                return null;
            }
            if (!match.group(1).isEmpty()) {
                name = match.group(1);
            }
            if (name.isBlank()) {
                return null;
            }
            var f = field(name, match.group(4));
            if (f == null) {
                return null;
            }
            leaves.add(
                    FilterNode.leaf(
                            f.field().key(),
                            operator(match.group(2)),
                            new BigDecimal(match.group(3))));
        }
        return leaves.size() == 1 ? leaves.getFirst() : FilterNode.and(leaves);
    }

    static String operator(String op) {
        return NumericComparison.required(op);
    }

    private @Nullable SpokenField field(String name, String unit) {
        var src = request.source();
        return SpokenField.resolve(name, unit, src.ds(), src.model(), src.scope(), src.metrics());
    }
}

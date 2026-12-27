package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Metric;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 两个集合共同限定记录计数。沿用整棵筛选树，重叠记录只计一次。 */
record SpokenRecordSet(SpokenValues values, List<Metric> metrics, Metric count) {
    private static final Pattern ALTERNATIVES =
            Pattern.compile(
                    "^(?:来自|属于|是)?(.{1,24}?)(?:或者|或)(?:来自|属于|是)?(.{1,24}?)的(.{1,18}?)(?:一共|总共|共)?有?(?:几|多少)(.{1,4}?)(?:[，,](?:两个条件)?都(?:符合|满足)的只(?:数|算|计)一次)?$");
    private static final Pattern EXCEPT =
            Pattern.compile(
                    "^(?:只统计|只看|统计)?(.{1,24}?)(?:以外|之外)(.{1,16}?)的(.{1,24}?)[，,]?(?:总共|一共|共)?有?(?:几|多少)(.{1,4})$");

    ParseOutcome.@Nullable Understood read(String text, Dates dates) {
        var body = text.replaceFirst("^" + Pattern.quote(values.ds().name()) + "[，,的]?", "");
        var match = ALTERNATIVES.matcher(body);
        boolean either = match.matches();
        String noun = count.name().replaceFirst("(?:数量|数)$", "");
        if (!either) {
            match = EXCEPT.matcher(body);
            if (!match.matches() || noun.length() < 2 || !match.group(3).endsWith(noun)) {
                return null;
            }
        }
        var limits = new SpokenRowLimits(values.ds(), values.scope(), values.model(), metrics);
        if (!limits.recordKey(count)
                || !limits.matchesObject(count, either ? match.group(3) : noun, match.group(4))) {
            return null;
        }
        String left = match.group(1);
        String right =
                either
                        ? match.group(2)
                        : match.group(3)
                                .substring(0, match.group(3).length() - noun.length())
                                .replaceFirst("的$", "");
        if (right.isEmpty()) {
            return null;
        }
        var a = values.uniqueDimension(List.of(left));
        var b = values.uniqueDimension(List.of(right));
        if (a == null
                || b == null
                || !either && (!a.name().equals(match.group(2)) || a.equals(b))) {
            return null;
        }
        var leaves =
                List.of(
                        FilterNode.leaf(a.key(), either ? "eq" : "ne", a.normalize(left)),
                        FilterNode.leaf(b.key(), "eq", b.normalize(right)));
        var query =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        values.ds().key(),
                        List.of(SemanticQuery.MetricRef.of(count.key())),
                        List.of(),
                        List.of(),
                        either ? FilterNode.or(leaves) : FilterNode.and(leaves),
                        null,
                        new TimeSpec(null, null, dates.range(), List.of(), null, null),
                        List.of(),
                        null,
                        null);
        values.queries().compile(query, values.model(), values.scope());
        var hints =
                List.of(
                        "指标：" + count.name(),
                        a.name()
                                + (either ? "为" : "不为")
                                + left
                                + (either ? " 或 " : " 且 ")
                                + b.name()
                                + "为"
                                + right,
                        "时间：" + dates.start() + " 至 " + dates.end());
        return new ParseOutcome.Understood(query, QuestionFrame.fromQuery(query, hints), "rule");
    }
}

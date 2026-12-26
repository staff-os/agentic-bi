package io.staffos.agent.nlq;

import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 将分组、展示列、排名范围作为一组约束核对。未归属的分句不能被当作语气词去掉。 */
record SpokenDisplay(SpokenColumns columns, List<Dimension> dimensions, SpokenValues values) {
    private static final String NUMBER = "(?:[1-9][0-9]?|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    private static final Pattern LIMIT =
            Pattern.compile("^(?:只)?(?:取|留|保留|看|列|给|要)?(?:前|头)(" + NUMBER + ")(?:名|个|项)?$");
    private static final Pattern ALL =
            Pattern.compile("^(?:不要|别|不用)只(?:列|看|给|取|显示)(?:出)?第[一1]名$|^(?:全部|都)(?:列出|显示|展示)$");
    private static final Pattern ARITY = Pattern.compile("^(" + NUMBER + ")(?:列|项|个指标)(?:都|全)要$");
    private static final Pattern EXCEPT = Pattern.compile("^(?:排除|除去|去掉|剔除|不包含|不含)(.+?)(?:之后|后)?$");
    private static final Pattern ORDER = Pattern.compile("^(?:金额|数值|数量|数额)?([高低大小多少])的?在前$");
    private static final Pattern TOP =
            Pattern.compile(
                    "^(?:只)?(?:取|留|保留|看|列出|给出|找出)?(.+?)最([多少高低大小])的?("
                            + NUMBER
                            + ")[个家种类处座条间所名]?(.*)$");

    record Result(QuestionFrame frame, @Nullable Boolean unlimitedOrder) {}

    @Nullable Result read(String raw, Dates dates) {
        if (!raw.matches(".*[，,；;].*")) {
            return null;
        }
        var clauses = raw.replaceFirst("[？?。]$", "").split("[，,；;]", -1);
        String body = null;
        Integer limit = null;
        Boolean order = null;
        Integer arity = null;
        boolean all = false;
        Map<String, List<String>> excluded = Map.of();
        for (String clause : clauses) {
            var take = LIMIT.matcher(clause);
            var direction = ORDER.matcher(clause);
            var count = ARITY.matcher(clause);
            var omit = EXCEPT.matcher(clause);
            if (take.matches() && limit == null) {
                limit = TimePhrases.number(take.group(1));
            } else if (ALL.matcher(clause).matches() && !all) {
                all = true;
            } else if (direction.matches() && order == null) {
                order = "低小少".contains(direction.group(1));
            } else if (count.matches() && arity == null) {
                arity = TimePhrases.number(count.group(1));
            } else if (omit.matches() && excluded.isEmpty()) {
                String value = omit.group(1);
                var dim = values.uniqueDimension(List.of(value));
                if (dim == null) {
                    return null;
                }
                excluded = Map.of(dim.key(), List.of(dim.normalize(value)));
            } else if (clause.matches("(?:取|用|看|查)的?数据")) {
                // 时间已由上游解析并绑定。
                continue;
            } else if (body == null) {
                body = clause;
            } else {
                return null;
            }
        }
        if (body == null) {
            return null;
        }
        return assemble(body, limit, order, arity, all, excluded, dates);
    }

    private @Nullable Result assemble(
            String body,
            Integer limit,
            Boolean order,
            Integer arity,
            boolean all,
            Map<String, List<String>> excluded,
            Dates dates) {
        if (body.isBlank()) {
            return null;
        }
        var explicit = SpokenOrder.direction(body);
        if (explicit != null) {
            if (order != null && !order.equals(explicit)) {
                return null;
            }
            order = explicit;
            body = SpokenOrder.withoutDirection(body);
        }
        var extreme = TOP.matcher(body);
        if (extreme.matches()) {
            boolean asc = "低小少".contains(extreme.group(2));
            if (limit != null || order != null && order != asc) {
                return null;
            }
            order = asc;
            limit = TimePhrases.number(extreme.group(3));
            body = "按" + extreme.group(4) + "的" + extreme.group(1);
        }
        if ((limit != null && all) || (order == null && (limit != null || all))) {
            return null;
        }
        var group = grouped(body.replaceFirst("^(?:请)?(?:把|将)?", ""));
        if (group == null
                || (arity != null && group.items().size() != arity)
                || order != null && group.items().size() != 1) {
            return null;
        }
        var frame =
                new QuestionFrame(
                        group.items().stream().map(Metric::key).toList(),
                        List.of(group.dimension()),
                        Map.of(),
                        excluded,
                        List.of(),
                        dates,
                        null,
                        null,
                        null,
                        null,
                        null,
                        limit,
                        Boolean.TRUE.equals(order),
                        null,
                        List.of(),
                        Extra.NONE);
        return new Result(frame, limit == null ? order : null);
    }

    private record Group(String dimension, List<Metric> items) {}

    private @Nullable Group grouped(String text) {
        Group found = null;
        for (var dimension : dimensions) {
            String name = Pattern.quote(dimension.name());
            var match =
                    Pattern.compile(
                                    "^(?:(?:不同|各|每|所有|全部|按照?)(?:个|家|类|种)?"
                                            + name
                                            + ")(?:的|按|分别|分组)?(.+)$")
                            .matcher(text);
            if (!match.matches()) {
                continue;
            }
            String phrase = match.group(1);
            var selected = columns.select(phrase);
            if (selected.isEmpty()) {
                var metric = columns.resolve(phrase.replaceFirst("(?:合计|总和|总计)$", ""));
                if (metric == null) {
                    continue;
                }
                selected = List.of(metric);
            }
            if (found != null) {
                return null;
            }
            found = new Group(dimension.key(), selected);
        }
        return found;
    }
}

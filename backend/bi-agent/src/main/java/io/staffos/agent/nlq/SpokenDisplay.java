package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 将分组、展示列、排名范围作为一组约束核对。未归属的分句不能被当作语气词去掉。 */
record SpokenDisplay(SpokenColumns columns, List<Dimension> dimensions, SpokenValues values) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final String NUMBER = "(?:[1-9][0-9]?|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    private static final Pattern LIMIT =
            Pattern.compile(
                    LEXICON.expand("^(?:只)?(?:{{display.action}})?(?:前|头)(")
                            + NUMBER
                            + ")(?:名|个|项)?$");
    private static final Pattern ALL =
            Pattern.compile("^(?:不要|别|不用)只(?:列|看|给|取|显示)(?:出)?第[一1]名$|^(?:全部|都)(?:列出|显示|展示)$");
    private static final Pattern ARITY = Pattern.compile("^(" + NUMBER + ")(?:列|项|个指标)(?:都|全)要$");
    private static final Pattern EXCEPT =
            Pattern.compile(LEXICON.expand("^(?:{{display.exclude}})(.+?)(?:之后|后)?$"));
    private static final Pattern ORDER = Pattern.compile("^(?:金额|数值|数量|数额)?([高低大小多少])的?在前$");
    private static final Pattern TOP =
            Pattern.compile(
                    LEXICON.expand("^(?:只)?(?:{{display.rank}})?(.+?)最([多少高低大小])的?(")
                            + NUMBER
                            + ")[个家种类处座条间所名]?(.*)$");

    @Nullable QuestionFrame read(String raw, Dates dates) {
        var ranking = new SpokenRanking(columns, dimensions).read(raw, dates);
        if (ranking != null) {
            return ranking;
        }
        if (!raw.matches(".*[，,；;].*")) {
            return null;
        }
        var corrected = allGroups(raw, dates);
        if (corrected != null) {
            return corrected;
        }
        var threshold = aggregateThreshold(raw, dates);
        if (threshold != null) {
            return threshold;
        }
        var combined = pooled(raw, dates);
        if (combined != null) {
            return combined;
        }
        return clauses(raw, dates);
    }

    private @Nullable QuestionFrame clauses(String raw, Dates dates) {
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

    /** 在同一句内撤回取值限定，旧值必须确属现在要求列全的维度。 */
    private @Nullable QuestionFrame allGroups(String text, Dates dates) {
        var match =
                Pattern.compile(
                                "^(?:本来|原先|之前)只(?:想|要)?看(.{1,20}?)[，,]现在(?:要|想|改为)?看(?:全部|所有)(.{1,20}?)分别有多少(.{2,24})$")
                        .matcher(text);
        if (!match.matches()) {
            return null;
        }
        var dim = values.uniqueDimension(List.of(match.group(1)));
        var metric = columns.resolve(match.group(3) + "数");
        if (dim == null
                || !dim.name().equals(match.group(2))
                || metric == null
                || !new SpokenRowLimits(
                                columns.dataset(),
                                values.scope(),
                                columns.model(),
                                columns.metrics())
                        .recordKey(metric)) {
            return null;
        }
        return summary(metric, List.of(dim.key()), Map.of(), List.of(), dates);
    }

    /** 汇总门槛只能约束结果分组，展示列必须和前文的分组、指标完全一致。 */
    private @Nullable QuestionFrame aggregateThreshold(String text, Dates dates) {
        var match =
                Pattern.compile(
                                LEXICON.expand(
                                        "^(.{2,24}?)(?:总数|合计|总和|总计)({{display.limit}})([0-9]{1,12})(.{1,6}?)的(.{1,24}?)[，,](?:列出|展示|显示)(.{1,24}?)[与和、](.{2,24})$"))
                        .matcher(text);
        if (!match.matches() || !match.group(5).equals(match.group(6))) {
            return null;
        }
        var metric = columns.resolve(match.group(1));
        var dims =
                dimensions.stream()
                        .filter(d ->
                                d.name().equals(match.group(5))
                                        || d.synonyms().contains(match.group(5)))
                        .toList();
        if (metric == null
                || !metric.equals(columns.resolve(match.group(7)))
                || !columns.additive(metric)
                || !match.group(4).equals(SpokenMetrics.unit(metric))
                || dims.size() != 1) {
            return null;
        }
        String op =
                switch (match.group(2)) {
                    case "至少", "不少于" -> "gte";
                    case "不超过" -> "lte";
                    case "低于", "小于" -> "lt";
                    default -> "gt";
                };
        var having =
                new Threshold(metric.key(), op, new java.math.BigDecimal(match.group(3)), null);
        return summary(metric, List.of(dims.getFirst().key()), Map.of(), List.of(having), dates);
    }

    /** 明确合为一组时，核对列举数、同维度取值、输出指标与单位。 */
    private @Nullable QuestionFrame pooled(String text, Dates dates) {
        var match =
                Pattern.compile(
                                LEXICON.expand(
                                                "^(?:把|将)?(.{1,64}?)(?:{{display.merge}})一组[，,](?:这)?(")
                                        + SpokenMembers.NUMBER
                                        + ")"
                                        + SpokenMembers.CLASSIFIER
                                        + "(?:合起来|合计|加起来|一共|总共)有?多少(.+)$")
                        .matcher(text);
        if (!match.matches()) {
            return null;
        }
        var terms = List.of(match.group(1).split("(?:以及|[、和与及，,])", -1));
        if (terms.size() < 2
                || terms.size() > 8
                || terms.contains("")
                || terms.size() != TimePhrases.number(match.group(2))) {
            return null;
        }
        var choices =
                columns.metrics().stream()
                        .filter(m ->
                                !SpokenMetrics.unit(m).isBlank()
                                        && match.group(3).startsWith(SpokenMetrics.unit(m))
                                        && m.equals(
                                                columns.resolve(
                                                        match.group(3)
                                                                .substring(
                                                                        SpokenMetrics.unit(m)
                                                                                .length()))))
                        .toList();
        var dim = values.uniqueDimension(terms);
        if (choices.size() != 1 || !columns.additive(choices.getFirst()) || dim == null) {
            return null;
        }
        return summary(
                choices.getFirst(),
                List.of(),
                Map.of(dim.key(), terms.stream().map(dim::normalize).toList()),
                List.of(),
                dates);
    }

    private static QuestionFrame summary(
            Metric metric,
            List<String> groups,
            Map<String, List<String>> filters,
            List<Threshold> having,
            Dates dates) {
        var frame =
                new QuestionFrame(
                        List.of(metric.key()),
                        groups,
                        filters,
                        Map.of(),
                        having,
                        dates,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        Extra.NONE);
        return frame;
    }

    private @Nullable QuestionFrame assemble(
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
        return bindColumns(body, limit, order, arity, all, excluded, dates);
    }

    private @Nullable QuestionFrame bindColumns(
            String body,
            Integer limit,
            Boolean order,
            Integer arity,
            boolean all,
            Map<String, List<String>> excluded,
            Dates dates) {
        if ((limit != null && all) || (order == null && (limit != null || all))) {
            return null;
        }
        if (arity != null && order == null && excluded.isEmpty()) {
            var listed = columns.separate(body.replaceFirst("^的", ""));
            if (!listed.isEmpty() && listed.size() == arity) {
                return new QuestionFrame(
                        listed.stream().map(Metric::key).toList(),
                        List.of(),
                        Map.of(),
                        Map.of(),
                        List.of(),
                        dates,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        Extra.NONE);
            }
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
        return order == null ? frame : frame.sortedByValue(order);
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

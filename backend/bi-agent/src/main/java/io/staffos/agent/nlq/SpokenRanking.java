package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 多次声明的排名依据必须指向同一列。原始指标、方向、分组与限制同时生效。 */
record SpokenRanking(SpokenColumns columns, List<Dimension> dimensions) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final Pattern WHICH =
            Pattern.compile(
                    LEXICON.expand(
                            "^哪(?:{{rank.counter}})?(.{1,16}?)的(.{2,24}?)(最低|垫底|最高|最多|最少)[？?，,](?:请)?(?:列出?|显示|展示)(.{1,16}?)[和与、](.{2,24})$"));
    private static final Pattern EXTREME =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:按|根据)的?(.{2,24}?)[，,](?:请)?(?:找出|取|列出|显示)(.{1,20}?)最([长短高低多少])的?([1-9][0-9]?|[一二两三四五六七八九十])(?:{{rank.place}})?(.{1,16}?)(?:[，,](?:并|同时)?(?:列出|显示|展示)(.{2,24}))?$"));
    private static final Pattern BY = Pattern.compile("^(.{2,24}?)按(.{1,16}?)(?:分组)?$");

    @Nullable QuestionFrame read(String raw, Dates dates) {
        String text = raw.replaceFirst("^[，,]", "").replaceFirst("[。?？]$", "");
        var which = WHICH.matcher(text);
        if (which.matches()) {
            var group = dimension(which.group(4));
            var metric = columns.resolve(which.group(2));
            if (group == null
                    || metric == null
                    || !metric.equals(columns.resolve(which.group(5)))
                    || !refersTo(group, which.group(1))) {
                return null;
            }
            return rank(metric, group, 1, which.group(3).matches("垫底|最低|最少"), dates);
        }
        var extreme = EXTREME.matcher(text);
        if (extreme.matches()) {
            var metric = columns.resolve(extreme.group(1));
            var group = dimension(extreme.group(5));
            if (group == null
                    || metric == null
                    || !names(metric, extreme.group(2))
                    || extreme.group(6) != null && !names(metric, extreme.group(6))
                    || "长短".contains(extreme.group(3)) && !duration(metric)) {
                return null;
            }
            return rank(
                    metric,
                    group,
                    TimePhrases.number(extreme.group(4)),
                    "短低少".contains(extreme.group(3)),
                    dates);
        }
        return ordered(text, dates);
    }

    private @Nullable QuestionFrame ordered(String text, Dates dates) {
        String[] clauses = text.split("[，,]", -1);
        if (clauses.length > 2) {
            return null;
        }
        var ascending = SpokenOrder.direction(clauses[0]);
        if (ascending == null) {
            return null;
        }
        String body =
                SpokenOrder.withoutDirection(clauses[0])
                        .replaceFirst("^" + Pattern.quote(columns.dataset().name()) + "的?", "");
        var by = BY.matcher(body);
        if (!by.matches()) {
            return null;
        }
        var metric = columns.resolve(by.group(1));
        var group = dimension(by.group(2));
        if (metric == null || group == null) {
            return null;
        }
        if (clauses.length == 2) {
            var target = Pattern.compile("^按(.{1,24}?)来?排(?:列)?$").matcher(clauses[1]);
            if (!target.matches() || !names(metric, target.group(1))) {
                return null;
            }
        }
        return rank(metric, group, null, ascending, dates);
    }

    private boolean names(Metric metric, String text) {
        var explicit = columns.resolve(text);
        if (explicit != null) {
            return explicit.equals(metric);
        }
        if (columns.metrics().stream()
                .anyMatch(m ->
                        m.name().equalsIgnoreCase(text)
                                || m.synonyms().stream().anyMatch(n -> n.equalsIgnoreCase(text)))) {
            return false;
        }
        if (text.matches("金额|钱数|数额")) {
            return "元".equals(SpokenMetrics.unit(metric));
        }
        if (!duration(metric)) {
            return false;
        }
        if (text.matches("用时|时长|耗时")) {
            return true;
        }
        var agg = columns.model().caliber(metric.defaultCaliber()).orElseThrow().aggregation();
        return agg != null
                && agg.fn() == AggFunction.AVG
                && text.equals("平均" + metric.unit() + "数");
    }

    private static boolean duration(Metric metric) {
        return metric.unit().matches("秒|毫秒|分钟|小时|天");
    }

    private @Nullable Dimension dimension(String name) {
        var matches =
                dimensions.stream()
                        .filter(d -> d.name().equals(name) || d.synonyms().contains(name))
                        .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private boolean refersTo(Dimension group, String noun) {
        var candidates =
                dimensions.stream()
                        .filter(d -> d.name().startsWith(noun) || d.synonyms().contains(noun))
                        .toList();
        return candidates.equals(List.of(group));
    }

    private static QuestionFrame rank(
            Metric metric, Dimension group, @Nullable Integer limit, boolean asc, Dates dates) {
        var frame =
                new QuestionFrame(
                        List.of(metric.key()),
                        List.of(group.key()),
                        Map.of(),
                        Map.of(),
                        List.of(),
                        dates,
                        null,
                        null,
                        null,
                        null,
                        null,
                        limit,
                        asc,
                        null,
                        List.of(),
                        Extra.NONE);
        return limit == null ? frame.sortedByValue(asc) : frame;
    }
}

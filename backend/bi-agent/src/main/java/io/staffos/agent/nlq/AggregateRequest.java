package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 组内比例、按单位分摊和每笔均值。所有口径均取目录中的同源、同时间定义。 */
record AggregateRequest(CatalogRequest request) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Pattern RATIO =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:按|按照|各|每个?)(.{1,18}?)(?:分别)?(?:{{aggregate.context}}|，|,|各自|按|看|算|计算){1,4}(.+?)占(.+)$"));
    private static final Pattern RATE =
            Pattern.compile(
                    LEXICON.expand(
                            "^每(?:个|一)?(.{2,12}?)(?:平均|分摊|平摊)(?:{{aggregate.verb}})?了?多少(.{1,16}?)[，,](?:用|按)?(?:总量|合计|总额)除以总(.{1,14})$"));
    private static final Pattern AVERAGE =
            Pattern.compile(
                    "^(?:按|按照|各个?|每个)(.{1,20}?)(?:分别)?(?:统计|计算|查看|汇总)?每(?:一)?(.{1,18}?)的?平均(.{2,30})$");

    static String numeratorPrefix(
            SpokenCalculations source, String left, String right, Metric metric) {
        var words = new ArrayList<>(metric.synonyms());
        words.add(metric.name());
        words.add(right);
        return words.stream()
                .filter(w -> !w.isBlank() && left.endsWith(w) && metric.equals(source.measure(w)))
                .max(java.util.Comparator.comparingInt(String::length))
                .map(w -> left.substring(0, left.length() - w.length()).replaceFirst("的$", ""))
                .orElse(left);
    }

    /** 只改写语法标记，保留左右两侧的所有限定。 */
    static String proportion(String text) {
        var inside = Pattern.compile("^(.+?)在(.+?)中(?:的)?(?:占比|比例|比重)$").matcher(text);
        if (inside.matches()) {
            return inside.group(1) + "占" + inside.group(2);
        }
        var compared = Pattern.compile("^(.+?)(?:和|与)(.+?)相比(?:占|是几成)$").matcher(text);
        return compared.matches() ? compared.group(1) + "占" + compared.group(2) : text;
    }

    ParseOutcome.@Nullable Understood read(String text) {
        if (text.matches(".*(?:去重|独立|不同).*")) {
            var allocated = CountRequest.allocation(text, request);
            if (allocated != null) {
                return allocated;
            }
        }
        if (text.contains("占")) {
            var inside =
                    Pattern.compile(
                                    "^(?:各个?|每个?|按照?)(.{1,20}?)(?:内部|之内|里面|组内|中)[，,]?(.{2,36}?)的?占比$")
                            .matcher(text);
            if (inside.matches()) {
                String group = inside.group(1);
                return subset(group, inside.group(2), "");
            }
            var ratio = RATIO.matcher(text);
            if (ratio.matches()) {
                return subset(ratio.group(1), ratio.group(2), ratio.group(3));
            }
        }
        var average = AVERAGE.matcher(text);
        if (average.matches()) {
            return average(average.group(1), average.group(2), average.group(3));
        }
        var trailing =
                Pattern.compile(
                                "^每一?(.{1,18}?)的?平均(.{2,24}?)[，,]?按(.{1,16}?)(?:分组|细分|拆开看|拆分|分别统计)$")
                        .matcher(text);
        if (trailing.matches()) {
            return average(trailing.group(3), trailing.group(1), trailing.group(2));
        }
        var allocated = allocation(text);
        if (allocated != null) {
            return allocated;
        }
        var rate = RATE.matcher(text);
        if (rate.matches()) {
            return rate(rate);
        }
        var count = request.source().count();
        if (count != null && count.name().length() >= 3) {
            String obj = Pattern.quote(count.name().replaceFirst("数$", ""));
            var internal =
                    Pattern.compile(
                                    "^(.{1,20}?)有?(?:几成|多少(?:比例|百分比))的("
                                            + obj
                                            + ")(.{1,24}?)(?:了)?$")
                            .matcher(text);
            if (internal.matches()) {
                return countShare(internal);
            }
        }
        return null;
    }

    private ParseOutcome.@Nullable Understood allocation(String text) {
        if (!text.startsWith("每")) {
            return null;
        }
        var src = request.source();
        var m =
                Pattern.compile("^每一?(.{2,30}?)(?:平摊|分摊|均摊|对应)(?:的)?(?:多少|几)(.{2,30})$")
                        .matcher(text);
        if (!m.matches()) {
            return null;
        }
        var above = request.measure(m.group(2));
        var choices =
                src.metrics().stream()
                        .filter(src::plainSum)
                        .filter(metric -> {
                            String unit = SpokenMetrics.unit(metric);
                            return !unit.isBlank()
                                    && m.group(1).startsWith(unit)
                                    && metric.equals(
                                            request.measure(m.group(1).substring(unit.length())));
                        })
                        .toList();
        return choices.size() == 1 ? ratio(above, choices.getFirst()) : null;
    }

    private ParseOutcome.@Nullable Understood rate(java.util.regex.Matcher rate) {
        var denominator = request.measure(rate.group(1) + "数");
        if (denominator == null || !denominator.name().endsWith(rate.group(3))) {
            return null;
        }
        var options =
                request.source().metrics().stream()
                        .filter(m ->
                                request.source().summable(m)
                                        && QualifiedRequest.matchesUnit(m, rate.group(2)))
                        .toList();
        return options.size() == 1 ? ratio(options.getFirst(), denominator) : null;
    }

    private ParseOutcome.@Nullable Understood ratio(@Nullable Metric top, @Nullable Metric bottom) {
        var src = request.source();
        if (top == null
                || bottom == null
                || !src.summable(top)
                || !src.summable(bottom)
                || !src.plainSum(top)
                || !src.plainSum(bottom)
                || !Objects.equals(
                        src.model().caliber(top.defaultCaliber()).orElseThrow().timeField(),
                        src.model().caliber(bottom.defaultCaliber()).orElseThrow().timeField())) {
            return null;
        }
        var plan = src.division(top, bottom, null);
        return plan == null ? null : src.query(plan, request.dates(), List.of(), false, false);
    }

    private ParseOutcome.@Nullable Understood average(String label, String noun, String name) {
        var src = request.source();
        var dim = request.dimension(label);
        var count = src.count();
        if (dim == null || count == null || !record(count)) {
            return null;
        }
        String object = count.name().replaceFirst("(?:数量|数)$", "");
        if (!object.equals(noun)
                && !(count.unit().equals("单") && noun.equals("张" + object))
                && !noun.equals(count.unit() + object)
                && !noun.equals(count.unit())
                && !noun.equals("条记录")
                && !(count.unit().equals("单") && noun.equals("张单"))) {
            return null;
        }
        var total = request.measure(name);
        if (total == null
                || !src.summable(total)
                || !src.plainSum(total)
                || !Objects.equals(
                        src.model().caliber(total.defaultCaliber()).orElseThrow().timeField(),
                        src.ds().timeField())) {
            return null;
        }
        var plan = src.division(total, count, null);
        return plan == null
                ? null
                : src.query(plan, request.dates(), List.of(dim.key()), false, false);
    }

    private boolean record(Metric count) {
        var src = request.source();
        return new SpokenRowLimits(src.ds(), src.scope(), src.model(), src.metrics())
                .recordKey(count);
    }

    private ParseOutcome.@Nullable Understood countShare(java.util.regex.Matcher match) {
        var src = request.source();
        var count = src.count();
        if (count == null || !record(count) || !count.name().equals(match.group(2) + "数")) {
            return null;
        }
        var common = selection(match.group(1));
        var part = selection(match.group(3));
        if (common == null || part == null || common.dimension().equals(part.dimension())) {
            return null;
        }
        var original = SpokenCalculations.subset(count, part);
        return src.query(
                new SpokenCalculations.Plan(
                        count, original.projection(), count, common, original.label()),
                request.dates(),
                List.of(),
                false,
                false);
    }

    private SpokenCalculations.@Nullable Selection selection(String qualifier) {
        var filter = request.selection(qualifier);
        if (filter == null
                || !"eq".equals(filter.op())
                || !(filter.value() instanceof String value)) {
            return null;
        }
        return new SpokenCalculations.Selection(
                request.source().model().dimension(filter.field()).orElseThrow(), value);
    }

    private ParseOutcome.@Nullable Understood subset(
            String label, String numerator, String denominator) {
        var src = request.source();
        var group = request.dimension(label);
        if (group == null) {
            return null;
        }
        String suffix = denominator.replaceFirst("的?(?:百分比|比例|比重|几成|多少)$", "");
        if (!suffix.isEmpty()
                && !suffix.matches(
                        "^(?:(?:本组|组内)|(?:每个?|该|各个?|本)" + Pattern.quote(label) + ").*")) {
            return null;
        }
        String tail =
                suffix.replaceFirst(
                        "^(?:本组|组内|(?:每个?|该|各个?|本)" + Pattern.quote(label) + ")的?(?:全部|所有|总)?", "");
        SpokenCalculations.Plan found = null;
        for (var metric : src.metrics()) {
            if (!(src.summable(metric) && src.plainSum(metric)
                    || metric.equals(src.count()) && record(metric))) {
                continue;
            }
            if (!numerator.endsWith(metric.name()) || !sameBase(metric, tail, suffix)) {
                continue;
            }
            String prefix =
                    numerator
                            .substring(0, numerator.length() - metric.name().length())
                            .replaceFirst("的$", "");
            var sub = selection(prefix);
            if (sub == null || sub.dimension().equals(group)) {
                continue;
            }
            if (found != null) {
                return null;
            }
            found = SpokenCalculations.subset(metric, sub);
        }
        return found == null
                ? null
                : src.query(found, request.dates(), List.of(group.key()), false, false);
    }

    private boolean sameBase(Metric metric, String term, String suffix) {
        if (suffix.isEmpty() || metric.equals(request.measure(term))) {
            return true;
        }
        if (!suffix.endsWith("总" + term)) {
            return false;
        }
        return switch (term) {
            case "额" -> SpokenMetrics.unit(metric).matches("元|美元|欧元|港币");
            case "数" -> metric.equals(request.source().count());
            case "量" ->
                    !SpokenMetrics.unit(metric).matches("元|美元|欧元|港币|%|‰")
                            && !metric.equals(request.source().count());
            default -> false;
        };
    }
}

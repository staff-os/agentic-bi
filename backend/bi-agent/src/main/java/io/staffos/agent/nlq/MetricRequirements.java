package io.staffos.agent.nlq;

import io.staffos.agent.nlq.Leftover.Word;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 在去掉「多少」等口语词之前，按出现位置核对每个指标的计量要求。 */
final class MetricRequirements {
    private MetricRequirements() {}

    private enum Kind {
        AMOUNT,
        ITEMS,
        ORDERS,
        PEOPLE,
        TIMES,
        RATE,
        COUNT,
        UNKNOWN
    }

    // 与记录计数共用常见量词。保留句尾单字单位，避免清理口语词时丢掉。
    private static final String CLASSIFIERS = "张条份台起家辆场例宗趟票批通册本套箱袋包只把支间项名";
    private static final Pattern MEASURE =
            Pattern.compile(
                    "总金额|金额|总额|件数|单数|笔数|人数|人次|次数|数量|总数|总量|"
                            + "(?:有|是)?(?:多少|几)\\s*["
                            + CLASSIFIERS
                            + "](?=[？?，,。！!呢啊吗呀\\s]|$)|"
                            + "(?:来自|涉及|折合|值|有|是)?(?:多少|几)(?:块?钱|元|件|单|笔|个?人|位|次)|"
                            + "(?<=\\s)[额量率]");
    private static final Pattern FIGURE =
            Pattern.compile(".*(?:率|额|价|费|成本|利润|毛利|净利|货值|价值|天数|时长|周期|周转|原因数)$");
    private static final Pattern JOIN = Pattern.compile("(?:以及|还有|加上|[和与及跟、])[\\s的]*$");
    private static final Pattern ALSO = Pattern.compile("[，,\\s]*(?:再|也|顺便)(?:看看|看一?下|看)\\s*$");

    /** 「库存值多少钱」仅在同名对象有唯一、可查询的「库存金额」时改用该指标。 */
    static List<Hit> resolveAmounts(
            String question,
            List<Hit> hits,
            SemanticModel model,
            Scope scope,
            SemanticSearch search) {
        if (!question.matches("(?s).*(?:多少|几)(?:块?钱|元).*")) {
            return hits;
        }
        List<Hit> bound = new ArrayList<>(hits);
        for (Hit hit : hits) {
            if (hit.kind() != SemanticSearch.Kind.METRIC
                    || model.metric(hit.key()).map(m -> matches(m, Kind.AMOUNT)).orElse(false)) {
                continue;
            }
            Matcher occurrence =
                    Pattern.compile(Pattern.quote(hit.matchedText()), Pattern.CASE_INSENSITIVE)
                            .matcher(question);
            if (!occurrence.find()) {
                continue;
            }
            int start = occurrence.start();
            Matcher unit = MEASURE.matcher(question).region(occurrence.end(), question.length());
            if (!unit.lookingAt() || requested(unit.group()) != Kind.AMOUNT || occurrence.find()) {
                continue;
            }
            String name = hit.matchedText() + "金额";
            List<Hit> exact =
                    search.search(model, name, scope).stream()
                            .filter(h -> h.kind() == SemanticSearch.Kind.METRIC && h.exact())
                            .filter(h ->
                                    model.metric(h.key())
                                            .map(m -> matches(m, Kind.AMOUNT))
                                            .orElse(false))
                            .toList();
            if (exact.size() == 1) {
                Hit match = exact.getFirst();
                bound.set(
                        bound.indexOf(hit),
                        new Hit(
                                match.kind(),
                                match.key(),
                                match.name(),
                                "",
                                match.matchedOn(),
                                question.substring(start, unit.end()),
                                true,
                                match.score()));
            }
        }
        return bound;
    }

    private record Mention(int start, int end, Metric metric) {}

    private static final Pattern EXPENSE =
            Pattern.compile("花了?多少([\\p{IsHan}]{2,12})费(?=[，,。？！?!、\\s]|$)");
    private static final Pattern LINK = Pattern.compile("来自\\s*|带来了?多少\\s*");
    private static final Pattern NEGATED = Pattern.compile("[不非未没无]\\s*$");

    /** 只在明确询问支出的句式里，把「运输费」绑定到唯一的可查询金额指标「运输花费」或「运输费用」。 */
    static List<Hit> expenses(
            String question,
            List<Hit> hits,
            SemanticModel model,
            Scope scope,
            SemanticSearch search) {
        Matcher phrase = EXPENSE.matcher(question);
        if (!phrase.find()) {
            return hits;
        }
        List<Hit> result = new ArrayList<>(hits);
        do {
            String shortName = phrase.group(1) + "费";
            if (hits.stream()
                    .anyMatch(h ->
                            shortName.contains(h.matchedText())
                                    || h.matchedText().contains(shortName))) {
                continue;
            }
            var candidates = new java.util.LinkedHashMap<String, Hit>();
            for (String suffix : List.of("花费", "费用")) {
                for (Hit hit : search.search(model, phrase.group(1) + suffix, scope)) {
                    if (hit.exact() && hit.kind() == SemanticSearch.Kind.METRIC) {
                        candidates.put(hit.key(), hit);
                    }
                }
            }
            if (candidates.size() == 1) {
                Hit match = candidates.values().iterator().next();
                if (model.metric(match.key()).map(m -> matches(m, Kind.AMOUNT)).orElse(false)) {
                    result.add(
                            new Hit(
                                    match.kind(),
                                    match.key(),
                                    match.name(),
                                    "",
                                    match.matchedOn(),
                                    shortName,
                                    true,
                                    match.score()));
                }
            }
        } while (phrase.find());
        return result;
    }

    /** 只消去紧邻已绑定取值或指标的连接词，保留未识别的主体、排除条件和语气。 */
    static String connectors(String question, String rest, List<Hit> hits) {
        Matcher link = LINK.matcher(question);
        StringBuilder out = new StringBuilder(rest);
        while (link.find()) {
            if (NEGATED.matcher(question).region(0, link.start()).find()) {
                continue;
            }
            boolean source = link.group().startsWith("来自");
            var kind = source ? SemanticSearch.Kind.DIMENSION_VALUE : SemanticSearch.Kind.METRIC;
            for (var hit : hits) {
                String word = hit.matchedText();
                if (hit.kind() != kind
                        || !question.regionMatches(true, link.end(), word, 0, word.length())) {
                    continue;
                }
                // 「直播团」不能只认出「直播」就丢掉后面的单字。
                int end = link.end() + word.length();
                if (!source
                        || end == rest.length()
                        || !Character.isLetterOrDigit(rest.charAt(end))
                        || "的和与及".indexOf(rest.charAt(end)) >= 0) {
                    Conditions.blank(out, link.start(), link.end());
                    break;
                }
            }
        }
        return out.toString();
    }

    /** 同一个指标可能重复出现，目录的返回顺序与句中的顺序也可能不同。 */
    private static List<Mention> mentions(Unsupported.Asked a, SemanticModel model) {
        List<Mention> found = new ArrayList<>();
        for (var hit : a.hits()) {
            if (hit.kind() != SemanticSearch.Kind.METRIC) {
                continue;
            }
            var metric = model.metric(hit.key()).orElseThrow();
            Matcher m =
                    Pattern.compile(Pattern.quote(hit.matchedText()), Pattern.CASE_INSENSITIVE)
                            .matcher(a.question());
            while (m.find()) {
                found.add(new Mention(m.start(), m.end(), metric));
            }
        }
        found.sort(
                Comparator.comparingInt(Mention::start)
                        .thenComparing(Comparator.comparingInt(Mention::end).reversed()));
        List<Mention> ordered = new ArrayList<>();
        for (Mention item : found) {
            if (ordered.isEmpty() || ordered.getLast().end() <= item.start()) {
                ordered.add(item);
            }
        }
        return ordered;
    }

    static List<Word> unmet(Unsupported.Asked a, SemanticModel model, List<String> metrics) {
        Word excluded = Leftover.leftOut(a.question(), a.unread());
        if (excluded != null) {
            return List.of(excluded);
        }
        if (a.unread().isBlank()) {
            return List.of();
        }
        List<Word> units =
                MEASURE.matcher(a.unread())
                        .results()
                        .map(m -> new Word(m.start(), m.group()))
                        .toList();
        List<Mention> named = mentions(a, model);
        List<Metric> inherited = metrics.stream().flatMap(k -> model.metric(k).stream()).toList();
        StringBuilder rest = new StringBuilder(a.unread());
        List<Word> missing = new ArrayList<>();
        boolean listed = listedTogether(a.question(), named, units);
        for (int i = 0; i < units.size(); i++) {
            Word word = units.get(i);
            Kind requested = requested(word.text());
            Ratio ratio = a.calc().ratio();
            List<Metric> targets =
                    ratio != null && word.at() >= ratio.spans().getLast().end()
                            // 「GMV除以订单数是多少元」问的是每单多少元，按分子的单位核对。
                            ? model.metric(ratio.numerator()).stream().toList()
                            : listed
                                    ? List.of(named.get(i).metric())
                                    : targets(named, inherited, word.at());
            if (targets.isEmpty()
                    || targets.stream().anyMatch(m -> !matches(m, requested, word.text()))) {
                missing.add(
                        new Word(
                                word.at(),
                                word.text(),
                                targets.size() == 1 ? targets.getFirst() : null));
            }
            Conditions.blank(rest, word.at(), word.at() + word.text().length());
        }
        for (Word word : Leftover.words(rest.toString())) {
            if (repeatsTimeBasis(a.question(), word, inherited)) {
                continue;
            }
            var bound = targets(named, inherited, word.at());
            missing.add(
                    bound.size() == 1 && FIGURE.matcher(word.text()).matches()
                            ? new Word(word.at(), word.text(), bound.getFirst())
                            : word);
        }
        missing.sort(Comparator.comparingInt(Word::at));
        return missing;
    }

    /** 「按发起退款时间」只有在所有指标都明示当日发起的退款口径时才可省略。 */
    private static boolean repeatsTimeBasis(String question, Word word, List<Metric> metrics) {
        String basis = word.text();
        return !metrics.isEmpty()
                && question.substring(0, word.at()).endsWith("按")
                && question.startsWith("时间", word.at() + basis.length())
                && metrics.stream()
                        .allMatch(m -> m.description().replace("的", "").startsWith("当日" + basis));
    }

    /** 「GMV和订单数，金额和单数」是并列说明，紧贴指标的「库存金额」只约束库存。 */
    private static boolean listedTogether(String question, List<Mention> named, List<Word> units) {
        if (named.size() < 2 || named.size() != units.size()) {
            return false;
        }
        int end = named.getLast().end();
        if (units.getFirst().at() <= end
                || !question.substring(end, units.getFirst().at()).matches("[\\s，,的]+(?:分别)?")) {
            return false;
        }
        for (int i = 1; i < units.size(); i++) {
            Word prev = units.get(i - 1);
            String between =
                    question.substring(prev.at() + prev.text().length(), units.get(i).at());
            if (!JOIN.matcher(between.strip()).matches()) {
                return false;
            }
        }
        return true;
    }

    private static List<Metric> targets(List<Mention> named, List<Metric> inherited, int at) {
        if (named.isEmpty()) {
            return inherited;
        }
        for (Mention item : named.reversed()) {
            if (item.end() <= at) {
                return List.of(item.metric());
            }
        }
        return List.of(named.getFirst().metric());
    }

    private static Kind requested(String text) {
        return switch (text.charAt(text.length() - 1)) {
            case '元', '钱', '额' -> Kind.AMOUNT;
            case '件' -> Kind.ITEMS;
            case '单', '笔' -> Kind.ORDERS;
            case '人', '位' -> Kind.PEOPLE;
            case '次' -> Kind.TIMES;
            case '率' -> Kind.RATE;
            default ->
                    switch (text) {
                        case "件数" -> Kind.ITEMS;
                        case "单数", "笔数" -> Kind.ORDERS;
                        case "人数" -> Kind.PEOPLE;
                        case "次数" -> Kind.TIMES;
                        default -> Kind.COUNT;
                    };
        };
    }

    /** 无显式指标时，模型补出的指标也要能解释动作，防止「退了多少钱」命中销售额。 */
    static boolean describes(Word word, SemanticModel model, List<String> metrics) {
        if (metrics.size() != 1) {
            return false;
        }
        String action = word.text().replaceFirst("了$", "");
        String meaning =
                switch (action) {
                    case "卖", "卖出", "售出" -> "销售|成交|交易";
                    case "退", "退回", "退还" -> "退款|退货";
                    default -> Pattern.quote(action);
                };
        return model.metric(metrics.getFirst())
                .map(m ->
                        Pattern.compile(meaning)
                                .matcher(m.name() + " " + String.join(" ", m.synonyms()))
                                .find())
                .orElse(false);
    }

    private static boolean matches(Metric metric, Kind requested, String wording) {
        char unit = wording.charAt(wording.length() - 1);
        if (CLASSIFIERS.indexOf(unit) < 0) {
            return matches(metric, requested);
        }
        String actual = metric.unit().strip().replaceFirst("^[十百千万亿]+", "");
        return actual.equals(String.valueOf(unit))
                || unit == '名' && kind(metric) == Kind.PEOPLE
                || unit == '张' && kind(metric) == Kind.ORDERS;
    }

    private static boolean matches(Metric metric, Kind requested) {
        Kind actual = kind(metric);
        return actual == requested
                || requested == Kind.COUNT
                        && (actual == Kind.ORDERS
                                || actual == Kind.ITEMS
                                || actual == Kind.PEOPLE
                                || actual == Kind.TIMES);
    }

    private static Kind kind(Metric metric) {
        String unit = metric.unit().strip().toUpperCase(Locale.ROOT).replaceFirst("^[十百千万亿]+", "");
        if ("percent".equalsIgnoreCase(metric.format()) || unit.matches("[%％‰]")) {
            return Kind.RATE;
        }
        if ("currency".equalsIgnoreCase(metric.format())
                || unit.matches("(?:CNY|RMB|USD|EUR|GBP|HKD|JPY|[¥￥$€£]|[^/]*[元币])(?:/.*)?")) {
            return Kind.AMOUNT;
        }
        return switch (unit) {
            case "件" -> Kind.ITEMS;
            case "单", "笔" -> Kind.ORDERS;
            case "人", "位" -> Kind.PEOPLE;
            case "次", "人次" -> Kind.TIMES;
            case "个" -> Kind.COUNT;
            default -> Kind.UNKNOWN;
        };
    }

    static String explain(List<Word> words, String names, SemanticModel model, Scope scope) {
        if (words.stream().noneMatch(w -> w.target() != null)) {
            return "没有识别到" + names + "，忽略它会影响结果";
        }
        List<String> reasons = new ArrayList<>();
        for (Word word : words) {
            Metric target = word.target();
            if (target == null || !SemanticSearch.queryable(model, target, scope)) {
                reasons.add("没有识别到「" + word.text() + "」");
            } else {
                String unit = target.unit().isBlank() ? "" : "的单位是「" + target.unit() + "」，";
                reasons.add("「" + target.name() + "」" + unit + "无法回答「" + word.text() + "」");
            }
        }
        return String.join("。", reasons);
    }

    /** 改问时一起移除连接词，仍须由用户点选后重新解析。 */
    static String without(String question, List<Word> words) {
        StringBuilder rest = new StringBuilder(question);
        for (Word word : words.reversed()) {
            String before = rest.substring(0, word.at());
            Matcher join = JOIN.matcher(before);
            Matcher also = ALSO.matcher(before);
            int from = join.find() ? join.start() : also.find() ? also.start() : word.at();
            int end = word.at() + word.text().length();
            Matcher evaluation = Leftover.EVAL_QUESTION.matcher(rest).region(end, rest.length());
            if (evaluation.lookingAt()) {
                end = evaluation.end();
            }
            if (from == word.at() && end < rest.length() && "和与及、".indexOf(rest.charAt(end)) >= 0) {
                end++;
            }
            rest.delete(from, end);
        }
        return rest.toString();
    }
}

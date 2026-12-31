package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 计数和明细的说法：有多少订单、工单有几张、列出订单明细。 */
final class RecordWords {
    private static final Vocabulary LEXICON = Vocabulary.of("requirements");

    private static final String CLASSIFIER = "(?:人次|[张个笔单条次份台件起家辆场例宗趟票批位名])?";
    private static final String END = "(?!\\p{IsHan})|(?=[了呢啊吗呀])";

    /** 要求逐条列出。 */
    static final Pattern DETAIL = Pattern.compile("明细(?:记录|数据|清单|列表|表)?|逐[条笔单](?:列出|展示|查看)?|原始记录");

    private static final Pattern LIST = Pattern.compile("^.*?(?:列出|列一下|有哪些|是哪些).*$");

    /** 单位的同义写法。 */
    private static final Map<String, String> UNITS =
            Map.of(
                    "千瓦时", "度", "kwh", "度", "公斤", "千克", "kg", "千克", "分", "分钟", "min", "分钟", "时",
                    "小时", "h", "小时", "块", "元");

    private RecordWords() {}

    static String unit(String unit) {
        String u = unit.strip().toLowerCase(Locale.ROOT);
        return UNITS.getOrDefault(u, u);
    }

    /** 名词与它的计数指标。一个名词可能对应几张表，由后续步骤选择或追问。 */
    private static Map<String, List<Metric>> nouns(SemanticModel model, Scope scope) {
        Map<String, List<Metric>> out = new LinkedHashMap<>();
        for (Metric m : model.metrics()) {
            String id = m.defaultCaliber();
            MetricCaliber c = id == null ? null : model.caliber(id).orElse(null);
            var a = c == null ? null : c.aggregation();
            if (a == null
                    || a.fn() != AggFunction.COUNT && a.fn() != AggFunction.COUNT_DISTINCT
                    || !c.filters().isEmpty()
                    || !SemanticSearch.queryable(model, m, scope)) {
                continue;
            }
            Set<String> own = new LinkedHashSet<>();
            List<String> names = new ArrayList<>(List.of(m.name()));
            names.addAll(m.synonyms());
            for (String name : names) {
                String text = name.substring(name.lastIndexOf('·') + 1);
                if (text.matches(".{2,}数")) {
                    own.add(text.substring(0, text.length() - 1));
                }
            }
            own.forEach(n -> out.computeIfAbsent(n, k -> new ArrayList<>()).add(m));
        }
        for (RecordTable t : RecordTable.of(model, scope)) {
            Metric count = model.metric(t.count()).orElseThrow();
            for (String n : t.nouns()) {
                List<Metric> known = out.computeIfAbsent(n, k -> new ArrayList<>());
                if (known.isEmpty()) {
                    known.add(count);
                }
            }
        }
        return out;
    }

    /** 把「有多少订单」「工单有几张」识别为对应的计数指标，已识别的指标不受影响。 */
    static List<Hit> counted(
            String question, List<Hit> hits, SemanticModel model, Scope scope, boolean detail) {
        boolean listed = detail && hits.stream().noneMatch(h -> h.kind() == Kind.METRIC);
        hits = amounts(question, hits, model, scope);
        if (!listed && !question.matches("(?s).*(?:多少|几|最[多少]).*")) {
            return hits;
        }
        var nouns = nouns(model, scope);
        for (String noun :
                nouns.keySet().stream()
                        .sorted(Comparator.comparingInt(String::length).reversed())
                        .toList()) {
            String span = span(question, noun, nouns.keySet(), hits, listed);
            if (span == null) {
                continue;
            }
            List<Hit> out = new ArrayList<>();
            for (Hit h : hits) {
                // 「有多少患者」里的患者是计数对象，不是分组。
                if (h.kind() == Kind.METRIC || !only(question, h.matchedText(), span)) {
                    out.add(h);
                }
            }
            for (Metric m : nouns.get(noun)) {
                out.add(
                        new Hit(
                                Kind.METRIC,
                                m.key(),
                                m.name(),
                                "",
                                "synonym",
                                span,
                                true,
                                span.length()));
            }
            if (span.equals(noun) && !listed || question.contains("多少" + noun)) {
                // 「回款最多」可能指笔数，也可能指金额，两个都列出来请用户选择。
                model.metrics().stream()
                        .filter(m -> m.name().matches(Pattern.quote(noun) + "(?:总?金?额|费用?)"))
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .filter(m ->
                                nouns.get(noun).stream()
                                        .anyMatch(n ->
                                                model.datasetsOf(n.key())
                                                        .equals(model.datasetsOf(m.key()))))
                        .filter(m -> !question.matches("(?s).*(?:多少|几)\\s*[张个笔单条次份台件起].*"))
                        .forEach(m ->
                                out.add(
                                        new Hit(
                                                Kind.METRIC,
                                                m.key(),
                                                m.name(),
                                                "",
                                                "synonym",
                                                span,
                                                true,
                                                span.length())));
            }
            return out;
        }
        return hits;
    }

    private static @org.jspecify.annotations.Nullable String span(
            String question, String noun, Set<String> others, List<Hit> hits, boolean listed) {
        String n = Pattern.quote(noun);
        if (listed) {
            return question.contains(noun) ? noun : null;
        }
        List<Pattern> forms =
                List.of(
                        Pattern.compile(
                                "(?:(?:一共|总共|共计|共)\\s*)?有?\\s*(?:多少|几)\\s*"
                                        + CLASSIFIER
                                        + "\\s*"
                                        + n
                                        + "(?:"
                                        + END
                                        + ")"),
                        Pattern.compile(
                                n
                                        + "\\s*(?:一共|总共|共计?|总计|大概|大约)?\\s*(?:有|是)?\\s*(?:多少|几)\\s*"
                                        + CLASSIFIER
                                        + "(?:"
                                        + END
                                        + ")"));
        Matcher direct =
                Pattern.compile("(?:多少|几)\\s*" + CLASSIFIER + "\\s*" + n).matcher(question);
        if (direct.find()
                && hits.stream()
                        .noneMatch(h ->
                                h.kind() == Kind.METRIC
                                        && question.startsWith(
                                                h.matchedText(), direct.end() - noun.length()))) {
            return direct.group().strip();
        }
        for (Pattern p : forms) {
            Matcher m = p.matcher(question);
            if (m.find() && !named(m.group(), hits)) {
                return m.group().strip();
            }
        }
        Matcher most = Pattern.compile(n + "(?=最[多少](?!\\p{IsHan}*[额量费]))").matcher(question);
        if (most.find()) {
            return noun;
        }
        // 「有多少未支付的订单」中间的限定另行识别。
        Matcher gap =
                Pattern.compile(
                                "(?:多少|几)\\s*"
                                        + CLASSIFIER
                                        + "([\\p{IsHan}A-Za-z0-9]{1,14}?)的?("
                                        + n
                                        + ")(?:"
                                        + END
                                        + ")")
                        .matcher(question);
        return gap.find()
                        && !named(gap.group(), hits)
                        && others.stream()
                                .noneMatch(o -> !noun.contains(o) && gap.group(1).contains(o))
                        && question.indexOf(noun) == question.lastIndexOf(noun)
                ? noun
                : null;
    }

    private static boolean named(String span, List<Hit> hits) {
        return hits.stream()
                .anyMatch(h -> h.kind() == Kind.METRIC && span.contains(h.matchedText()));
    }

    private static boolean only(String question, String text, String span) {
        return span.contains(text) && !question.replace(span, " ").contains(text);
    }

    /** 是否要求逐条列出。「列出昨天的充电订单」以记录名称结尾时也算。 */
    static boolean detail(String question, List<RecordTable> tables) {
        if (DETAIL.matcher(question).find()) {
            return true;
        }
        String q = question.replaceAll("[？?。！!\\s]+$", "");
        return LIST.matcher(q).matches()
                && tables.stream().flatMap(t -> t.nouns().stream()).anyMatch(q::endsWith);
    }

    /** 能认出要列哪张表，但其中的度量不允许逐条展示时，说明原因。 */
    static ParseOutcome.@org.jspecify.annotations.Nullable Clarify unlisted(
            String question, Object plain, List<RecordTable> tables, SemanticModel model) {
        List<String> metrics =
                plain instanceof RuleBasedQuestionParser.Mentions m
                        ? m.said().metrics()
                        : List.of();
        for (RecordTable t : tables) {
            boolean about =
                    metrics.isEmpty()
                            ? t.nouns().stream().anyMatch(question::contains)
                            : t.holds(metrics, model);
            boolean hidden =
                    metrics.size() == 1
                            && model.metric(metrics.getFirst())
                                    .filter(m ->
                                            t.measures().stream()
                                                    .anyMatch(x ->
                                                            x.sum() == null
                                                                    && x.names()
                                                                            .contains(m.name())))
                                    .isPresent();
            if (about && (hidden || t.measures().stream().allMatch(x -> x.sum() == null))) {
                return new ParseOutcome.Clarify(
                        "「"
                                + t.nouns().getFirst()
                                + "」的数值字段属于内部信息或不是可直接展示的字段，不能逐条列出。可以改问合计或按维度拆分的结果。",
                        "replace",
                        question,
                        List.of());
            }
        }
        return null;
    }

    /** 去掉不改变含义的词：指标所在表的记录名称和名称开头的词，以及与指标单位一致的「多少分钟」。 */
    static String neutral(
            String question,
            String unread,
            List<String> metrics,
            List<RecordTable> tables,
            SemanticModel model) {
        StringBuilder rest = new StringBuilder(unread);
        for (RecordTable t : tables) {
            if (t.holds(metrics, model)) {
                for (Leftover.Word w : Leftover.words(unread)) {
                    if (t.nouns().contains(w.text())
                            || SourceSubject.names(t.dataset(), question, w.at(), w.text())) {
                        Conditions.blank(rest, w.at(), w.at() + w.text().length());
                    }
                }
            }
        }
        Set<String> units = new LinkedHashSet<>();
        metrics.forEach(k -> model.metric(k).ifPresent(m -> units.add(unit(m.unit()))));
        if (units.size() == 1 && !units.contains("")) {
            Matcher m =
                    Pattern.compile("(?:多少|几)\\s*(\\p{IsHan}{1,3}|[A-Za-z]{1,4})").matcher(rest);
            if (m.find() && units.contains(unit(m.group(1)))) {
                Conditions.blank(rest, m.start(), m.end());
            }
        }
        return ObjectNouns.people(rest.toString(), people(metrics, model));
    }

    /** 指标所在表里按标识去重计数的对象，例如患者。 */
    private static Set<String> people(List<String> metrics, SemanticModel model) {
        Set<String> sets = new LinkedHashSet<>();
        metrics.forEach(m -> sets.addAll(model.datasetsOf(m)));
        Set<String> out = new LinkedHashSet<>();
        for (Metric m : model.metrics()) {
            String id = m.defaultCaliber();
            MetricCaliber c = id == null ? null : model.caliber(id).orElse(null);
            var a = c == null ? null : c.aggregation();
            if (a != null
                    && a.fn() == AggFunction.COUNT_DISTINCT
                    && sets.equals(Set.of(c.dataset()))
                    && m.name().matches("\\p{IsHan}{2,}数")) {
                out.add(m.name().substring(0, m.name().length() - 1));
            }
        }
        return out;
    }

    /** 「理赔了多少钱」「报废多少件」：动词是指标名的开头，单位也一致。对应几个指标时由后续步骤追问。 */
    private static List<Hit> amounts(
            String question, List<Hit> hits, SemanticModel model, Scope scope) {
        Matcher m = HOW_MUCH.matcher(question);
        if (hits.stream().anyMatch(h -> h.kind() == Kind.METRIC) || !m.find()) {
            return hits;
        }
        String said = m.group(2).equals("钱") ? "元" : unit(m.group(2));
        List<Hit> out = new ArrayList<>(hits);
        for (int size = Math.min(4, m.group(1).length()); size >= 1; size--) {
            String verb = m.group(1).substring(m.group(1).length() - size);
            if (hits.stream().anyMatch(h -> h.matchedText().endsWith(verb))) {
                continue;
            }
            for (Metric x : model.metrics()) {
                String id = x.defaultCaliber();
                MetricCaliber c = id == null ? null : model.caliber(id).orElse(null);
                var a = c == null ? null : c.aggregation();
                String own = unit(x.unit()).replaceFirst("^[百千万亿]+(?=元$)", "");
                if (a != null
                        && a.fn() == AggFunction.SUM
                        && x.name()
                                .matches(Pattern.quote(verb) + "(?:总?金额|[数销产用]?量|额|费用?|.{1,2}数量)")
                        && own.equals(said)
                        && SemanticSearch.queryable(model, x, scope)) {
                    String span = question.substring(m.end(1) - size, m.end());
                    out.add(
                            new Hit(
                                    Kind.METRIC,
                                    x.key(),
                                    x.name(),
                                    "",
                                    "synonym",
                                    span,
                                    true,
                                    span.length()));
                }
            }
            if (out.size() > hits.size()) {
                return out;
            }
        }
        return hits;
    }

    private static final Pattern HOW_MUCH =
            Pattern.compile(
                    LEXICON.expand("(\\p{IsHan}{1,8})了\\s*(?:一共|总共)?\\s*多少\\s*({{record.unit}})"));

    /** 同一个说法对应几个指标时，只保留能按问题里的维度和取值查询的。剩下一个就自动选定数据集，否则仍请用户选择。 */
    static List<Hit> narrowed(List<Hit> hits, SemanticModel model) {
        Map<String, Set<String>> byText = new LinkedHashMap<>();
        Map<String, Set<String>> dims = new LinkedHashMap<>();
        for (Hit h : hits) {
            (h.kind() == Kind.METRIC ? byText : dims)
                    .computeIfAbsent(
                            h.matchedText().toLowerCase(Locale.ROOT), k -> new LinkedHashSet<>())
                    .add(h.key());
        }
        if (dims.isEmpty() || byText.values().stream().allMatch(k -> k.size() == 1)) {
            return hits;
        }
        Set<String> drop = new LinkedHashSet<>();
        byText.values().stream()
                .filter(keys -> keys.size() > 1)
                .forEach(keys -> {
                    List<String> able =
                            keys.stream()
                                    .filter(k ->
                                            dims.values().stream()
                                                    .allMatch(any -> covers(model, k, any)))
                                    .toList();
                    if (!able.isEmpty()) {
                        keys.stream().filter(k -> !able.contains(k)).forEach(drop::add);
                    }
                });
        return hits.stream()
                .filter(h -> h.kind() != Kind.METRIC || !drop.contains(h.key()))
                .toList();
    }

    private static boolean covers(SemanticModel model, String metric, Set<String> anyOf) {
        List<String> datasets = model.datasetsOf(metric);
        return !datasets.isEmpty()
                && anyOf.stream()
                        .anyMatch(d ->
                                datasets.stream()
                                        .allMatch(k ->
                                                model.dataset(k)
                                                        .flatMap((Dataset ds) ->
                                                                ds.fieldForDimension(d))
                                                        .isPresent()));
    }
}

package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 处理已绑定指标以外的名词。限定值只使用请求人可见的原值或目录中正式声明的别名。 */
record SpokenValues(
        Dataset ds,
        SemanticModel model,
        Scope scope,
        QueryService queries,
        List<Dimension> dimensions) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final String NUMBER = SpokenMembers.NUMBER;
    private static final Pattern EXCLUDE =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:除了?|不含|不包含|排除|去掉|剔除)(.+?)(?:{{value.beyond}})?[，,]?(?:其他|其余|剩余|还?剩下?的?)(.*)$"));
    private static final Pattern SUBTRACT =
            Pattern.compile(
                    "^(.*?)(?:之?中|里面|内)?[，,；;](?:请|再)?(?:扣除|去掉|剔除|排除|不计入|不包含?)(.+?)(?:的部分|部分|的记录)$");
    private static final Pattern CONTRIBUTOR =
            Pattern.compile("^(.*?)(?:之?中|里|内)?[，,；;]?(?:其中)?(?:有多少|多少)(?:是)?(?:来自|属于|出自)(.+)$");
    private static final String CLASSIFIER = SpokenMembers.CLASSIFIER;
    private static final Pattern ENUMERATED =
            Pattern.compile(
                    LEXICON.expand(
                                    "^(?:{{value.include}})?([^，,、和及与]{1,16}?(?:(?:以及|[，,、和及与])[^，,、和及与]{1,16}?){1,7}?)这?(")
                            + NUMBER
                            + ")"
                            + CLASSIFIER);

    /** 数词修饰分组时核对完整值域，不能把数量当成排名上限。 */
    @Nullable String numbered(String text, List<String> groups) {
        for (var d : dimensions) {
            var match =
                    Pattern.compile(
                                    "^("
                                            + NUMBER
                                            + ")"
                                            + CLASSIFIER
                                            + Pattern.quote(d.name())
                                            + "的?")
                            .matcher(text);
            if (!match.find()) {
                continue;
            }
            var available = queries.values(d.key(), ds, model, scope, List.of());
            if (available.isEmpty()
                    || !available.get().complete()
                    || available.get().values().size() != TimePhrases.number(match.group(1))) {
                return null;
            }
            groups.add(d.key());
            return match.replaceFirst("");
        }
        return null;
    }

    /** 记录数需指明对象或数据源，且在提到量词时必须与口径一致。 */
    @Nullable String count(String text, Metric count, Map<String, List<String>> filters) {
        String noun = count.name().replaceFirst("(?:数量|数)$", "");
        String source = ds.name();
        if (noun.length() < 2 || source.length() < 2) {
            return null;
        }
        if (text.matches(Pattern.quote(source) + "的?(?:数量|总数|记录数)")
                || text.matches("(?:一共|总共)?有?(?:多少|几)" + Pattern.quote(noun))) {
            return "";
        }
        // 用业务对象末尾的量名代指记录时，前半句必须是可确认的状态。
        String tail = noun.substring(noun.length() - 1) + "数";
        if (noun.length() >= 3
                && text.endsWith(tail)
                && !text.contains(noun)
                && state(text.substring(0, text.length() - tail.length()), filters)) {
            return "";
        }
        if (count.unit().isBlank()) {
            return null;
        }
        String how = "(?:一共|总共)?有?(?:几|多少)" + Pattern.quote(count.unit());
        String body = text.replaceFirst(how, "");
        if (!body.equals(text) && (body.contains(noun) || body.contains(source))) {
            // 表名的末端可能与记录名的起始部分重合。
            String object = body.contains(source) ? source : noun;
            for (int i = Math.min(source.length(), noun.length()); i >= 2; i--) {
                if (source.endsWith(noun.substring(0, i))
                        && body.contains(source + noun.substring(i))) {
                    object = source + noun.substring(i);
                    break;
                }
            }
            body =
                    body.replaceFirst(Pattern.quote(object), "")
                            .replaceFirst("的?$", "")
                            .replaceFirst("^(?:一共|总共)", "");
            if (body.isBlank()) {
                return "";
            }
            return state(body, filters) ? "" : null;
        }
        return null;
    }

    private boolean state(String word, Map<String, List<String>> filters) {
        var states = dimensions.stream().filter(d -> RecordLanguage.state(d)).toList();
        if (states.size() != 1 || word.isBlank() || word.length() > 24 || !filters.isEmpty()) {
            return false;
        }
        String key = states.getFirst().key();
        String stem = word.replaceFirst("了$", "");
        var candidates = new ArrayList<String>();
        candidates.add(word);
        if (!word.equals(stem) && stem.length() >= 2) {
            candidates.add(stem);
            candidates.add("已" + stem);
        }
        var result = queries.values(key, ds, model, scope, candidates);
        if (result.isEmpty() || !result.get().complete() || result.get().values().size() != 1) {
            return false;
        }
        filters.put(key, result.get().values());
        return true;
    }

    @Nullable String exclude(String text, Map<String, List<String>> excluded) {
        var subtract = SUBTRACT.matcher(text);
        if (subtract.matches()) {
            var term = subtract.group(2);
            var dimension = uniqueDimension(List.of(term));
            if (dimension == null) {
                return null;
            }
            excluded.put(dimension.key(), List.of(dimension.normalize(term)));
            return subtract.group(1);
        }
        var m = EXCLUDE.matcher(text);
        if (!m.matches()) {
            return text;
        }
        String term = m.group(1);
        var d = uniqueDimension(List.of(term));
        if (d == null) {
            return null;
        }
        var value = d.normalize(term);
        if (!verified(d.key(), List.of(value))) {
            return null;
        }
        String suffix = m.group(2);
        for (String label : RecordLanguage.dimensionNames(d, dimensions)) {
            if (suffix.startsWith(label)) {
                suffix = suffix.substring(label.length());
                break;
            }
        }
        excluded.put(d.key(), List.of(value));
        return suffix;
    }

    /** 后置来源与前置对象共同限制同一指标，限定值必须在用户范围内可唯一定位。 */
    private @Nullable String contributor(String text, Map<String, List<String>> filters) {
        var match = CONTRIBUTOR.matcher(text);
        if (!match.matches()) {
            return text;
        }
        String value = match.group(2);
        var dimension = uniqueDimension(List.of(value));
        if (dimension == null || filters.containsKey(dimension.key())) {
            return null;
        }
        String term = match.group(1).replaceFirst("的$", "");
        String qualifier = term;
        Dimension named = null;
        for (var d : dimensions) {
            var marker =
                    Pattern.compile(
                                    "^(.+?)(?:这|该)(?:一?[个家种类处座条间所道项组批次名位])?"
                                            + Pattern.quote(d.name())
                                            + "$")
                            .matcher(term);
            if (marker.matches()) {
                if (named != null) {
                    return null;
                }
                named = d;
                qualifier = marker.group(1);
            }
        }
        if (!term.isEmpty() && !term.equals(ds.name())) {
            var other = named != null ? named : uniqueDimension(List.of(qualifier));
            if (other == null
                    || other.key().equals(dimension.key())
                    || filters.containsKey(other.key())) {
                return null;
            }
            var canonical = other.normalize(qualifier);
            if (!verified(other.key(), List.of(canonical))) {
                return null;
            }
            filters.put(other.key(), List.of(canonical));
        }
        filters.put(dimension.key(), List.of(dimension.normalize(value)));
        return "";
    }

    /** 无静态枚举的维度只核对当前列举的值。有一份未能验证就不能断言唯一。 */
    @Nullable Dimension uniqueDimension(List<String> terms) {
        if (dimensions.size() > 8) {
            return null;
        }
        Dimension found = null;
        for (var dim : dimensions) {
            var requested = terms.stream().map(dim::normalize).toList();
            if (requested.stream().distinct().count() != terms.size()) {
                return null;
            }
            var result = queries.values(dim.key(), ds, model, scope, requested);
            if (result.isEmpty() || !result.get().complete()) {
                return null;
            }
            if (result.get().values().containsAll(requested)) {
                if (found != null) {
                    return null;
                }
                found = dim;
            }
        }
        return found;
    }

    private @Nullable String enumerated(String text, Map<String, List<String>> filters) {
        var m = ENUMERATED.matcher(text);
        if (!m.find()) {
            return text;
        }
        var terms = List.of(m.group(1).split("(?:以及|[，,、和及与])", -1));
        if (terms.size() != TimePhrases.number(m.group(2)) || !filters.isEmpty()) {
            return null;
        }
        var dim = uniqueDimension(terms);
        if (dim == null) {
            return null;
        }
        filters.put(dim.key(), new ArrayList<>(terms.stream().map(dim::normalize).toList()));
        String rest = text.substring(m.end());
        var labels = new ArrayList<>(dim.synonyms());
        labels.add(dim.name());
        labels.sort(Comparator.comparingInt(String::length).reversed());
        for (String label : labels) {
            if (!label.isBlank() && rest.startsWith(label)) {
                return rest.substring(label.length());
            }
        }
        if (dim.name().length() >= 2
                && rest.length() >= 1
                && dim.name().endsWith(rest.substring(0, 1))
                && dimensions.stream().filter(d -> d.name().endsWith(rest.substring(0, 1))).count()
                        == 1
                && rest.substring(1).matches(LEXICON.expand("^(?:{{member.sum}}|[，,]|$).*"))) {
            return rest.substring(1);
        }
        return rest;
    }

    private boolean verified(String key, List<String> expected) {
        var found = queries.values(key, ds, model, scope, expected);
        return found.isPresent()
                && found.get().complete()
                && found.get().values().containsAll(expected);
    }

    /** 状态可能没有静态枚举，只将问句中带状态标记的片段发往授权取值接口。 */
    private boolean addStates(String text, Map<String, List<String>> hits) {
        var states = dimensions.stream().filter(d -> RecordLanguage.state(d)).toList();
        if (states.isEmpty()) {
            return true;
        }
        var possible = new java.util.LinkedHashSet<String>();
        var starts = Pattern.compile("[已未待]").matcher(text);
        while (starts.find()) {
            int offset = starts.start();
            for (int end = offset + 2; end <= Math.min(text.length(), offset + 24); end++) {
                possible.add(text.substring(offset, end));
            }
        }
        if (possible.isEmpty()) {
            return true;
        }
        if (possible.size() > 64 || states.size() > 4) {
            return false;
        }
        for (var d : states) {
            var result = queries.values(d.key(), ds, model, scope, List.copyOf(possible));
            if (result.isEmpty() || !result.get().complete()) {
                return false;
            }
            for (var value : result.get().values()) {
                if (possible.contains(value)) {
                    hits.computeIfAbsent(value, k -> new ArrayList<>()).add(d.key());
                }
            }
        }
        return true;
    }

    /** 无枚举的文件列也可核实明确的前置修饰语。只检查原句本身，禁止穷举值域猜测。 */
    private boolean modifier(String text, Map<String, List<String>> hits) {
        var match =
                Pattern.compile(
                                LEXICON.expand(
                                        "^([\\p{IsHan}A-Za-z0-9]{2,20})的(?:{{value.sum}})?$"))
                        .matcher(text);
        if (!match.matches() || dimensions.size() > 8) {
            return true;
        }
        String value = match.group(1);
        if (value.equals(ds.name())
                || value.matches(LEXICON.expand(".*(?:不含|除了?|{{value.exclude}}).*"))) {
            return true;
        }
        for (var d : dimensions) {
            String canonical = d.normalize(value);
            if (!d.values().isEmpty() && canonical.equals(value)) {
                continue;
            }
            var result =
                    queries.values(
                            d.key(),
                            ds,
                            model,
                            scope,
                            java.util.stream.Stream.of(value, canonical).distinct().toList());
            if (result.isEmpty() || !result.get().complete()) {
                return false;
            }
            if (!result.get().values().isEmpty()) {
                if (!result.get().values().equals(List.of(canonical))) {
                    return false;
                }
                hits.computeIfAbsent(value, k -> new ArrayList<>()).add(d.key());
            }
        }
        return true;
    }

    /** 已识别度量后，核对“取值 + 记录对象”里的修饰语。完整名称和缩短后的值同时可见时保留歧义。 */
    String recordModifier(String rest, Metric count, Map<String, List<String>> filters) {
        String noun = count.name().replaceFirst("(?:数量|数)$", "");
        if (noun.length() < 2 || dimensions.size() > 8 || !rest.contains(noun)) {
            return rest;
        }
        var token =
                Pattern.compile(
                                "^([\\p{IsHan}A-Za-z0-9]{2,20}?)的?"
                                        + Pattern.quote(noun)
                                        + LEXICON.expand("的?(?:{{value.total}})?$"))
                        .matcher(rest);
        if (!token.matches()) {
            return rest;
        }
        var value = token.group(1);
        if (value.matches(LEXICON.expand(".*(?:排除|除了?|{{value.stop}}).*"))) {
            return rest;
        }
        var options = List.of(value, value + noun);
        String key = null;
        for (var dimension : dimensions) {
            var found = queries.values(dimension.key(), ds, model, scope, options);
            if (found.isEmpty() || !found.get().complete()) {
                return rest;
            }
            var hits = found.get().values();
            if (!hits.isEmpty()) {
                if (key != null || !hits.equals(List.of(value))) {
                    return rest;
                }
                key = dimension.key();
            }
        }
        if (key == null) {
            return rest;
        }
        filters.put(key, List.of(value));
        return "";
    }

    /** 候选在不同维度重名时不根据列顺序代选。 */
    @Nullable String consume(String text, Map<String, List<String>> filters) {
        var scopeText = contributor(text, filters);
        if (scopeText == null) {
            return null;
        }
        var left = enumerated(scopeText, filters);
        if (left == null) {
            return null;
        }
        text = left;
        Map<String, List<String>> hits = new LinkedHashMap<>();
        for (var d : dimensions) {
            for (var v : d.values()) {
                String word = v.value();
                if (word.length() >= 2 && text.contains(word)) {
                    hits.computeIfAbsent(word, k -> new ArrayList<>()).add(d.key());
                }
            }
        }
        if (!addStates(text, hits) || !modifier(text, hits)) {
            return null;
        }
        for (var word :
                hits.keySet().stream()
                        .sorted(Comparator.comparingInt(String::length).reversed())
                        .toList()) {
            if (!text.contains(word)) {
                continue;
            }
            var keys = hits.get(word).stream().distinct().toList();
            if (keys.size() != 1) {
                return null;
            }
            var key = keys.getFirst();
            var dimension = model.dimension(key).orElseThrow();
            String phrase = text;
            var term =
                    RecordLanguage.qualifiers(dimension).stream()
                            .map(q -> word + q)
                            .filter(phrase::contains)
                            .findFirst()
                            .orElse(word);
            text = text.replaceFirst(Pattern.quote(term), "");
            var selected = new ArrayList<>(filters.getOrDefault(key, List.of()));
            String member = dimension.normalize(word);
            if (selected.contains(member)) {
                return null;
            }
            selected.add(member);
            filters.put(key, selected);
        }
        for (var e : filters.entrySet()) {
            if (!verified(e.getKey(), e.getValue())) {
                return null;
            }
            String label = model.dimension(e.getKey()).orElseThrow().name();
            var number =
                    Pattern.compile("(" + NUMBER + ")" + CLASSIFIER + Pattern.quote(label))
                            .matcher(text);
            if (number.find()) {
                if (TimePhrases.number(number.group(1))
                        != e.getValue().stream().distinct().count()) {
                    return null;
                }
                text = number.replaceFirst("");
            }
        }
        return text;
    }
}

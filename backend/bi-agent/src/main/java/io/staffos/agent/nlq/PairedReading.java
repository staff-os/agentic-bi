package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 两组成对成员组成两个交集的并集。无“的”时也须证明分词唯一，不猜列序或跨列笛卡尔积。 */
record PairedReading(CatalogRequest request) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Pattern SHAPE =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:{{pair.prefix}})?([^，,]{2,36}?)(?:以及|或者|和|与|或|、)([^，,]{2,36}?)(?:[，,]|的|(?=合计|总计|一共|共计|总共)|(?:这|以上)?(?:二|两|2)(?:个组合|组组合|种组合|组|项)的?)(.{2,32})$"));

    ParseOutcome.@Nullable Understood read(String text) {
        var match = SHAPE.matcher(text);
        if (!match.matches() || !text.matches(LEXICON.expand(".*(?:{{pair.sum}}).*"))) {
            return null;
        }
        var metric = request.measure(match.group(3));
        String a = match.group(1);
        String b = match.group(2);
        if (metric == null || !request.additive(metric) || a.contains("的") && b.contains("的")) {
            return null;
        }
        var filter = phrase(text.substring(0, match.end(2)));
        return filter == null ? null : request.answer(metric, filter, List.of(), null, null, null);
    }

    private static final Pattern EXCLUDED =
            Pattern.compile(LEXICON.expand("{{pair.exclude}}|除了?|以外|之外|不等于|不为|不是"));
    private static final Pattern SEPARATOR = Pattern.compile("以及|或者|和|与|或|、");

    private static boolean unsupported(String a, String b) {
        return a.equals(b)
                || EXCLUDED.matcher(a).find()
                || EXCLUDED.matcher(b).find()
                || SEPARATOR.matcher(a).find()
                || SEPARATOR.matcher(b).find();
    }

    /** 成员名自身可以包含连接词。只接受一种完整的两组切分，不以首个连接词决定边界。 */
    @Nullable FilterNode phrase(String text) {
        var parts = text.replaceFirst(LEXICON.expand("^(?:{{scope.include}})"), "");
        if (EXCLUDED.matcher(parts).find()) {
            return null;
        }
        var separators = SEPARATOR.matcher(parts);
        List<Split> candidates = new ArrayList<>();
        var words = new LinkedHashSet<String>();
        while (separators.find()) {
            var left = parts.substring(0, separators.start());
            var right = parts.substring(separators.end());
            if (left.length() < 2 || right.length() < 2 || left.equals(right)) {
                continue;
            }
            candidates.add(new Split(left, right));
            words.addAll(variants(left, right));
            if (words.size() > 96 || candidates.size() > 4) {
                return null;
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        words.add(parts);
        var matches = authorized(words);
        if (matches == null || matches.containsKey(parts)) {
            return null;
        }
        FilterNode found = null;
        for (var pair : candidates) {
            if (matches.containsKey(pair.left()) || matches.containsKey(pair.right())) {
                return null;
            }
            var result = bind(pair.left(), pair.right(), matches);
            if (result != null) {
                if (found != null) {
                    return null;
                }
                found = result;
            }
        }
        return found;
    }

    /** 影子复核只使用当前目录已有的成员，不能为了验证结果再发业务查询。 */
    static @Nullable FilterNode knownPair(String text, List<Dimension> dimensions) {
        var pair = ScopedReport.PAIR.matcher(text);
        if (!pair.matches() || dimensions.size() > 24) {
            return null;
        }
        var a = pair.group(1);
        var b = pair.group(2);
        if (unsupported(a, b)) {
            return null;
        }
        Map<String, List<Dimension>> matches = new LinkedHashMap<>();
        for (String term : variants(a, b)) {
            var options = dimensions.stream().filter(d -> d.findValue(term).isPresent()).toList();
            if (!options.isEmpty()) {
                matches.put(term, options);
            }
        }
        return matches.containsKey(a) || matches.containsKey(b) ? null : bind(a, b, matches);
    }

    private static @Nullable FilterNode bind(
            String a, String b, Map<String, List<Dimension>> assignments) {
        var first = resolve(a, assignments);
        var second = resolve(b, assignments);
        if (first == null
                || second == null
                || first.equals(second)
                || !first.keySet().equals(second.keySet())) {
            return null;
        }
        var keys = List.copyOf(first.keySet());
        var groups = List.of(branch(keys, first), branch(keys, second));
        return FilterNode.or(groups);
    }

    private static FilterNode branch(List<String> keys, Map<String, String> pair) {
        return FilterNode.and(
                keys.stream().map(k -> FilterNode.leaf(k, "eq", pair.get(k))).toList());
    }

    private static LinkedHashSet<String> variants(String a, String b) {
        var words = new LinkedHashSet<String>();
        for (String part : List.of(a, b)) {
            words.add(part);
            for (var split : splits(part)) {
                words.add(split.left());
                words.add(split.right());
            }
        }
        return words;
    }

    private record Split(String left, String right) {}

    /** 一个字也可以是完整编码。枚举全部非空切分，同时核对“的”作为成员首字与连接词的不同解释。 */
    private static List<Split> splits(String text) {
        var out = new ArrayList<Split>();
        for (int i = 1; i < text.length(); i++) {
            if (Character.isLowSurrogate(text.charAt(i))) {
                continue;
            }
            var left = text.substring(0, i);
            var right = text.substring(i);
            out.add(new Split(left, right));
            if (right.startsWith("的") && right.length() > 1) {
                out.add(new Split(left, right.substring(1)));
            }
        }
        return out;
    }

    /** 不允许同一写法在同一列内指向两个编码。 */
    private static boolean ambiguous(Dimension d, String term) {
        return d.values().stream()
                        .filter(v ->
                                v.value().equalsIgnoreCase(term)
                                        || v.text().equalsIgnoreCase(term)
                                        || v.aliases().stream().anyMatch(term::equalsIgnoreCase))
                        .map(Dimension.DimensionValue::value)
                        .distinct()
                        .limit(2)
                        .count()
                > 1;
    }

    /** 每个维度只探测一次有限的前后缀。整段本身是合法成员，或同一词可匹配不同列时，不能自动切开。 */
    private @Nullable Map<String, List<Dimension>> authorized(LinkedHashSet<String> words) {
        var src = request.source();
        if (src.dimensions().size() > 8 || words.size() > 96) {
            return null;
        }
        Map<String, List<Dimension>> matches = new LinkedHashMap<>();
        for (var d : src.dimensions()) {
            var labels = words.stream().map(d::normalize).distinct().toList();
            var visible = src.queries().values(d.key(), src.ds(), src.model(), src.scope(), labels);
            if (visible.isEmpty() || !visible.get().complete()) {
                return null;
            }
            var domain = visible.get().values();
            for (String value : words) {
                if (domain.contains(d.normalize(value))) {
                    matches.computeIfAbsent(value, key -> new ArrayList<>()).add(d);
                }
            }
        }
        return matches;
    }

    private static @Nullable Map<String, String> resolve(
            String text, Map<String, List<Dimension>> matches) {
        Map<String, String> answer = null;
        for (var split : splits(text)) {
            String left = split.left();
            String right = split.right();
            var a = matches.get(left);
            var b = matches.get(right);
            if (a == null || b == null) {
                continue;
            }
            if (a.size() != 1
                    || b.size() != 1
                    || answer != null
                    || ambiguous(a.getFirst(), left)
                    || ambiguous(b.getFirst(), right)
                    || a.getFirst().equals(b.getFirst())) {
                return null;
            }
            var one = a.getFirst();
            var two = b.getFirst();
            answer = new LinkedHashMap<>();
            answer.put(one.key(), one.normalize(left));
            answer.put(two.key(), two.normalize(right));
        }
        return answer;
    }

    /** 防守其他入口已生成的并列多选，不能把文本交错的取值错误扩成四种组合。 */
    static boolean crossed(String text, FilterNode filter, SemanticModel model) {
        var sets =
                filter.leaves().stream()
                        .filter(f ->
                                "in".equals(f.op())
                                        && f.value() instanceof List<?> list
                                        && list.size() > 1)
                        .toList();
        if (sets.size() < 2) {
            return false;
        }
        for (int i = 0; i < sets.size(); i++) {
            for (int j = i + 1; j < sets.size(); j++) {
                var left = positions(sets.get(i), text, model);
                var right = positions(sets.get(j), text, model);
                if (left.size() >= 2
                        && right.size() >= 2
                        && left.getFirst() < right.getLast()
                        && right.getFirst() < left.getLast()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Integer> positions(FilterNode f, String text, SemanticModel model) {
        var d = model.dimension(f.field()).orElse(null);
        if (d == null || !(f.value() instanceof List<?> list)) {
            return List.of();
        }
        List<Integer> offsets = new ArrayList<>();
        for (Object x : list) {
            if (x instanceof String key) {
                var variants = new ArrayList<>(List.of(key, d.text(key)));
                d.values().stream()
                        .filter(v -> v.value().equals(key))
                        .forEach(v -> variants.addAll(v.aliases()));
                variants.stream()
                        .filter(s -> !s.isEmpty() && text.contains(s))
                        .mapToInt(text::indexOf)
                        .min()
                        .ifPresent(offsets::add);
            }
        }
        return offsets.stream().distinct().sorted().toList();
    }
}

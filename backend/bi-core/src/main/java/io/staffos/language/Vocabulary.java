package io.staffos.language;

import java.text.Normalizer;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 语言包提供字面量，语法只使用命名词组和语义码。所有视图只读，按模块一次加载。 */
public final class Vocabulary {
    private static final Map<String, Vocabulary> CACHE = new ConcurrentHashMap<>();
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern SLOT = Pattern.compile("\\{\\{([A-Za-z0-9_.-]+)}}");
    private static final Map<String, Vocabulary> LOCAL = new ConcurrentHashMap<>();
    private final String section;
    private final Map<String, Map<String, List<String>>> sources;
    private final Map<String, List<String>> groups;
    private final Map<String, Map<String, String>> meanings = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> membership = new ConcurrentHashMap<>();
    private final Map<String, String> expressions = new ConcurrentHashMap<>();
    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();
    private final Map<String, String> templates = new ConcurrentHashMap<>();

    private Vocabulary(String section, Map<String, Map<String, List<String>>> sources) {
        this.section = section;
        this.sources = sources;
        var unique = new LinkedHashMap<String, LinkedHashSet<String>>();
        sources.values()
                .forEach(pack ->
                        pack.forEach((key, terms) ->
                                unique.computeIfAbsent(key, ignored -> new LinkedHashSet<>())
                                        .addAll(terms)));
        var merged = new LinkedHashMap<String, List<String>>();
        unique.forEach((key, terms) -> merged.put(key, List.copyOf(terms)));
        this.groups = java.util.Collections.unmodifiableMap(merged);
    }

    public static List<String> languages() {
        return LanguageResources.LANGUAGES;
    }

    public static Vocabulary of(String section) {
        return CACHE.computeIfAbsent(
                section, name -> new Vocabulary(name, LanguageResources.load(name)));
    }

    public static Vocabulary of(String section, String language) {
        if (!languages().contains(language)) {
            throw new IllegalArgumentException("未注册语言 " + language);
        }
        var all = of(section);
        return LOCAL.computeIfAbsent(
                section + "/" + language,
                ignored ->
                        new Vocabulary(
                                section,
                                Map.of(language, all.sources.getOrDefault(language, Map.of()))));
    }

    public Vocabulary except(String... excluded) {
        var selected = new LinkedHashMap<>(sources);
        for (String language : excluded) {
            if (!languages().contains(language)) {
                throw new IllegalArgumentException("未注册语言 " + language);
            }
            selected.remove(language);
        }
        return new Vocabulary(section, java.util.Collections.unmodifiableMap(selected));
    }

    public static String normalize(String text) {
        return SPACES.matcher(
                        Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT))
                .replaceAll(" ")
                .strip();
    }

    public List<String> keys(String prefix) {
        String start = prefix.isEmpty() ? "" : prefix + ".";
        return groups.keySet().stream().filter(k -> k.startsWith(start)).toList();
    }

    public boolean has(String key) {
        return groups.containsKey(key);
    }

    public List<String> terms(String key) {
        var words = groups.get(key);
        if (words == null) {
            throw new IllegalArgumentException("缺少词组 " + section + "/" + key);
        }
        return words;
    }

    public boolean is(String key, String text) {
        return membership
                .computeIfAbsent(
                        key,
                        k ->
                                terms(k).stream()
                                        .map(Vocabulary::normalize)
                                        .collect(Collectors.toUnmodifiableSet()))
                .contains(normalize(text));
    }

    /** 同一语义轴不允许按资源加载顺序选取含义。 */
    public String meaning(String prefix, String text) {
        return meanings.computeIfAbsent(prefix, this::index).getOrDefault(normalize(text), "");
    }

    private Map<String, String> index(String prefix) {
        var index = new LinkedHashMap<String, String>();
        for (var key : keys(prefix)) {
            String code = key.substring(prefix.isEmpty() ? 0 : prefix.length() + 1);
            for (String word : terms(key)) {
                String existing = index.putIfAbsent(normalize(word), code);
                if (existing != null && !existing.equals(code)) {
                    throw new IllegalStateException(
                            "同义项冲突 " + section + "/" + prefix + " " + existing + " / " + code);
                }
            }
        }
        if (index.isEmpty()) {
            throw new IllegalArgumentException("缺少语义组 " + section + "/" + prefix);
        }
        return Map.copyOf(index);
    }

    /** 仅在语法需要组合多个位置时嵌入字面词组；输入词条不能改变捕获组或引入正则操作。 */
    public String rx(String key) {
        return expressions.computeIfAbsent(key, k -> literals(terms(k)));
    }

    /** 已有分支语法中使用的有序字面量，保留原有短词优先级和外层捕获组编号。 */
    public String alternatives(String key) {
        return expressions.computeIfAbsent(
                "ordered:" + key,
                ignored ->
                        terms(key).stream().map(Pattern::quote).collect(Collectors.joining("|")));
    }

    /** 只允许代码中的语法模板引用命名词组，替换值已逐字转义，绝不从用户输入生成模板。 */
    public String expand(String grammar) {
        return templates.computeIfAbsent(
                grammar,
                raw ->
                        SLOT.matcher(raw)
                                .replaceAll(m ->
                                        java.util.regex.Matcher.quoteReplacement(
                                                alternatives(m.group(1)))));
    }

    public String rxGroup(String prefix) {
        return expressions.computeIfAbsent(
                prefix + ".*",
                ignored ->
                        literals(keys(prefix).stream().flatMap(k -> terms(k).stream()).toList()));
    }

    private static String literals(Collection<String> words) {
        if (words.isEmpty()) {
            throw new IllegalArgumentException("不允许空匹配");
        }
        return words.stream()
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .collect(Collectors.joining("|", "(?:", ")"));
    }

    public static String boundary(String expression) {
        return WordBoundary.expression(expression);
    }

    public static boolean inside(String text, int offset) {
        return WordBoundary.inside(text, offset);
    }

    public String words(String key) {
        return boundary(rx(key));
    }

    public Pattern pattern(String key) {
        return patterns.computeIfAbsent(
                key,
                k -> Pattern.compile(words(k), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }
}

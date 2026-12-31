package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** 从可见对象、量词和角色生成局部说法。词形只帮助定位，不授予指标或维度的访问权。 */
final class RecordLanguage {
    static final Vocabulary WORDS = Vocabulary.of("roles");
    private static final Pattern STORAGE = Pattern.compile(WORDS.rx("source.suffix") + "$");
    private static final Pattern GROUP = Pattern.compile(WORDS.rx("group.role") + "$");
    private static final Pattern QUANTITY = Pattern.compile(WORDS.rx("quantity.suffix") + "$");
    private static final Pattern QUALIFIER = Pattern.compile(WORDS.rx("dimension.qualifier") + "$");
    private static final Pattern STATE = Pattern.compile(WORDS.rx("state.role") + "$");

    private RecordLanguage() {}

    private static final Pattern ID_LABEL =
            Pattern.compile(
                    "(?iu)(?:.+"
                            + WORDS.rx("identity.suffix")
                            + "|"
                            + WORDS.rx("identity.document")
                            + "号|.*[批轮场班]号|.+[_-]id)");

    static boolean identity(Dataset ds, Dataset.DatasetField id, Metric count) {
        if (id.calculated() || !id.alias().equals(ds.baseAlias())) {
            return false;
        }
        return switch (id.semanticType()) {
            case IDENTIFIER -> true;
            case TIME -> id.key().equals(ds.timeField()) && count.name().endsWith("记录数");
            case DIMENSION ->
                    id.sensitivity() == 0
                            && ID_LABEL.matcher(
                                            java.util.Objects.toString(id.description(), "")
                                                    .split("：", 2)[0])
                                    .matches();
            default -> false;
        };
    }

    static String base(String text) {
        return STORAGE.matcher(text).replaceFirst("");
    }

    static String quantityStem(String text) {
        return QUANTITY.matcher(text).replaceFirst("");
    }

    static boolean state(Dimension dim) {
        return STATE.matcher(dim.name()).find();
    }

    static String literal(List<String> words) {
        return words.stream()
                .filter(w -> !w.isBlank())
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .collect(Collectors.joining("|", "(?:", ")"));
    }

    static String noun(Metric count) {
        return count.name().replaceFirst("(?:数量|数)$", "");
    }

    static Set<String> names(Metric metric) {
        var names = new LinkedHashSet<>(metric.synonyms());
        names.add(metric.name());
        return names;
    }

    /** 仅匹配完整来源名称或由其已经明示的记录名、存储后缀去除后得到的前缀。 */
    static String source(Dataset ds, @Nullable Metric count) {
        String base = base(ds.name());
        if (count != null) {
            for (var n : nouns(count)) {
                if (base.endsWith(n) && base.length() >= n.length() + 2) {
                    return base.substring(0, base.length() - n.length());
                }
            }
        }
        return base;
    }

    /** 「报名单」是「报名单数」所数的记录，正式名称和同义词都可以这样省略。 */
    static boolean recordName(Metric count, String name) {
        return count.name().replaceFirst("数$", "").equals(name)
                || name.length() >= 2 && count.synonyms().contains(name + "数");
    }

    /** 「走专线」「用转账」里的动作字不属于取值名称。 */
    static List<String> carried(Set<String> options) {
        return options.stream()
                .flatMap(o ->
                        Vocabulary.of("requirements").terms("value.carrier").stream()
                                .filter(c -> o.startsWith(c) && o.length() > c.length() + 1)
                                .map(c -> o.substring(c.length())))
                .toList();
    }

    static List<String> nouns(Metric count) {
        var names = new LinkedHashSet<String>();
        for (String label : names(count)) {
            String n = label.replaceFirst("(?:数量|数)$", "");
            if (n.length() < 2 || n.equals(label)) {
                continue;
            }
            names.add(n);
            for (var key : WORDS.keys("noun")) {
                if (WORDS.terms(key).stream().anyMatch(n::endsWith)) {
                    names.addAll(WORDS.terms(key));
                }
            }
        }
        return names.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    private static final Pattern ACTION_SUFFIX = Pattern.compile(WORDS.rx("activitySuffix") + "$");

    private static boolean namedByAction(String label, String action) {
        if (label.equals(action)) {
            return true;
        }
        if (!label.startsWith(action)) {
            return false;
        }
        return ACTION_SUFFIX.matcher(label.substring(action.length())).matches();
    }

    static List<String> activities(String... labels) {
        var out = new LinkedHashSet<String>();
        for (var key : WORDS.keys("activity")) {
            var words = WORDS.terms(key);
            if (Stream.of(labels)
                    .anyMatch(label ->
                            words.stream()
                                    .anyMatch(w -> w.length() > 1 && namedByAction(label, w)))) {
                out.addAll(words);
            }
        }
        return List.copyOf(out);
    }

    static boolean supports(String action, List<String> labels) {
        if (action.isBlank()) {
            return false;
        }
        if (action.length() > 1 && labels.stream().anyMatch(s -> namedByAction(s, action))) {
            return true;
        }
        return activities(labels.toArray(String[]::new)).contains(action);
    }

    /** 全称、已发布别名和唯一的类型后缀。若多个维度都能简称为同一个词则不推断。 */
    static List<String> dimensionNames(Dimension d, List<Dimension> dimensions) {
        var candidates = groupForms(d);
        for (var other : dimensions) {
            if (!other.key().equals(d.key())) {
                candidates.removeAll(groupForms(other));
            }
        }
        return candidates.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    private static Set<String> groupForms(Dimension d) {
        var names = new LinkedHashSet<>(d.synonyms());
        String label = d.name();
        names.add(label);
        var stem = GROUP.matcher(label).replaceFirst("");
        if (stem.length() >= 2) {
            names.add(stem);
        }
        for (var shortForm : WORDS.terms("group.unit")) {
            if (label.endsWith(shortForm) || label.equals(shortForm + "份")) {
                names.add(shortForm);
            }
        }
        names.removeIf(String::isBlank);
        return names;
    }

    static List<String> qualifiers(Dimension d) {
        var words = new ArrayList<String>();
        words.add(d.name());
        words.addAll(d.synonyms());
        var tail = QUALIFIER.matcher(d.name());
        if (tail.find() && tail.start() >= 2) {
            words.add(d.name().substring(0, tail.start()));
            words.add(tail.group());
        }
        return words.stream()
                .filter(s -> s.length() >= 2)
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    static String averageSubject(
            Dataset ds, Metric count, String term, String prefix, RecordTable table) {
        String noun = source(ds, count);
        var actions = activities(nouns(count).toArray(String[]::new));
        if (!actions.isEmpty()
                && noun.length() >= 2
                && term.matches("给" + Pattern.quote(noun) + literal(actions))) {
            return "";
        }
        if (term.length() >= 2
                && ds.name().startsWith(term)
                && table.nouns().stream().anyMatch(n -> prefix.equals(term + n))) {
            return "";
        }
        int at = term.indexOf("的");
        if (at > 0
                && term.length() - at > 2
                && ds.name().endsWith(term.substring(at + 1))
                && supports(term.substring(0, at), nouns(count))) {
            return "";
        }
        return term;
    }
}

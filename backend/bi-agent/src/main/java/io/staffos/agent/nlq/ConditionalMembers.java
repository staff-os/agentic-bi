package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 对同列列举做集合筛选，对不同列做交集。有孤立词、多种归属或不可见取值时不产生局部条件。 */
final class ConditionalMembers {
    private static final Vocabulary TERMS = Vocabulary.of("conditions");
    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final Pattern PREFIX =
            Pattern.compile("(?iu)^(" + Vocabulary.boundary(TERMS.rxGroup("filter")) + ") *");
    private static final Pattern OP =
            Pattern.compile(
                    "(?iu)^(%s|(?=\\p{Sm}|!)%s) *(.+)$"
                            .formatted(
                                    Vocabulary.boundary(TERMS.rxGroup("member")),
                                    TERMS.rxGroup("member")));
    private static final Pattern RESERVED =
            Pattern.compile(
                    "(?iu)"
                            + Vocabulary.boundary(
                                    String.join(
                                            "|",
                                            TERMS.rxGroup("clause"),
                                            TERMS.words("join.and"),
                                            TERMS.words("join.or"),
                                            TERMS.rx("guard.reserved"),
                                            QUERY.rx("member.forbidden"),
                                            TERMS.rx("filter.exclude"),
                                            QUERY.rx("sum"))));
    private static final Pattern DIVIDE =
            Pattern.compile("(?iu) *(?:、|" + TERMS.words("join.or") + ") *");

    private record Values(@Nullable String key, List<String> terms, boolean negative) {}

    private final Dataset dataset;
    private final LanguageCatalog catalog;
    private final List<Dimension> dimensions;
    private final List<Values> sets = new ArrayList<>();
    private final Map<String, List<String>> included = new LinkedHashMap<>();
    private final Map<String, List<String>> excluded = new LinkedHashMap<>();

    ConditionalMembers(Dataset dataset, LanguageCatalog catalog) {
        this.dataset = dataset;
        this.catalog = catalog;
        this.dimensions = catalog.dimensions(dataset);
    }

    Map<String, List<String>> included() {
        return Map.copyOf(included);
    }

    Map<String, List<String>> excluded() {
        return Map.copyOf(excluded);
    }

    boolean empty() {
        return sets.isEmpty();
    }

    boolean add(ConditionalText.Part part) {
        if (part.stage() == ConditionalText.Stage.TOTAL) {
            return false;
        }
        String phrase = part.text();
        var prefix = PREFIX.matcher(phrase);
        boolean hasPrefix = prefix.find();
        boolean negative = hasPrefix && TERMS.is("filter.exclude", prefix.group(1));
        if (hasPrefix) {
            phrase = prefix.replaceFirst("").strip();
        }
        var refs = catalog.groups(phrase, dimensions);
        String key = null;
        boolean list = hasPrefix;
        if (!refs.isEmpty()) {
            if (refs.size() != 1 || refs.getFirst().start() != 0) {
                return false;
            }
            key = refs.getFirst().key();
            phrase = phrase.substring(refs.getFirst().end()).strip();
            var op = OP.matcher(phrase);
            if (op.matches()) {
                String kind = TERMS.meaning("member", op.group(1));
                boolean opposite = kind.equals("except") || kind.equals("ne");
                if (kind.isEmpty() || negative && opposite) {
                    return false;
                }
                list = kind.equals("in") || kind.equals("except") || kind.equals("is");
                negative |= opposite;
                phrase = op.group(2).strip();
            } else if (!hasPrefix) {
                return false;
            }
        } else if (!hasPrefix) {
            return false;
        }
        return values(phrase, key, negative, list);
    }

    private boolean values(String phrase, @Nullable String key, boolean negative, boolean list) {
        if (phrase.startsWith("(") && phrase.endsWith(")")) {
            if (!list) {
                return false;
            }
            phrase = phrase.substring(1, phrase.length() - 1).strip();
        }
        String[] pieces = DIVIDE.split(phrase, -1);
        if (pieces.length > 6 || pieces.length > 1 && !list) {
            return false;
        }
        var terms = new ArrayList<String>();
        for (String partValue : pieces) {
            String value = partValue.strip();
            if (!LanguageInput.validMember(value)
                    || value.length() > 40
                    || RESERVED.matcher(value).find()
                    || terms.contains(value)) {
                return false;
            }
            terms.add(value);
        }
        sets.add(new Values(key, List.copyOf(terms), negative));
        return true;
    }

    /** 语法检查全部完成后才按当前身份核对真实值域。影子模式不读业务行。 */
    boolean verify(QueryService queries, boolean active, LanguageInput input) {
        if (sets.stream().mapToInt(s -> s.terms().size()).sum() > 10) {
            return false;
        }
        var resolver = new LanguageMembers(catalog, dataset, queries, active, input);
        for (var set : sets) {
            var bound = resolver.resolve(set.key(), set.terms());
            if (bound == null
                    || included.containsKey(bound.key())
                    || excluded.containsKey(bound.key())) {
                return false;
            }
            (set.negative() ? excluded : included).put(bound.key(), bound.values());
        }
        return true;
    }
}

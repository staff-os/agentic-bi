package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 仅消费有原文依据的语法位置。保留未解释的词，防止筛选、排序或分母被当成可丢弃的修饰语。 */
record LanguageRequest(
        List<String> metrics,
        List<String> groups,
        List<Predicate> predicates,
        boolean ratio,
        @Nullable Rank rank,
        boolean clearRank) {
    record Predicate(String key, String value, boolean negative) {}

    record Rank(int count, boolean ascending) {}

    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final Pattern PREFIX =
            LanguageWindow.words(QUERY.rxGroup("request") + "|" + QUERY.rx("retain.group"));
    private static final Pattern RANK =
            LanguageWindow.words(
                    "(%s|%s) *([1-9][0-9]{0,2})%s?"
                            .formatted(
                                    QUERY.rx("rank.top"),
                                    QUERY.rx("rank.bottom"),
                                    QUERY.rx("rank.suffix")));
    private static final Pattern SORT =
            LanguageWindow.words(
                    "(?:%s +)?(%s|%s)"
                            .formatted(
                                    QUERY.rx("sort.prefix"),
                                    QUERY.rx("sort.ascending"),
                                    QUERY.rx("sort.descending")));

    // 标记只指向本次授权目录中已经唯一识别的词项。
    private static final String DIMENSION = "#([0-9])";
    private static final Pattern GROUP =
            syntax(
                    "(?:%s|%s) *%s(?: *%s *%s)?(?: *%s)?|%s%s",
                    QUERY.words("group.edit"),
                    QUERY.words("group.by"),
                    DIMENSION,
                    QUERY.rx("group.and"),
                    DIMENSION,
                    QUERY.rx("group.suffix"),
                    DIMENSION,
                    QUERY.rx("group.postfix"));
    private static final Pattern LEADING_ACTION =
            Pattern.compile("(?iu)^" + QUERY.words("request.prefix") + " *(?=@0)");
    private static final Pattern REVERSE = syntax("^%s %s @0$", DIMENSION, QUERY.rx("group.by"));
    private static final Pattern SWITCH =
            syntax(
                    "^%s +%s(?: +%s)?$",
                    QUERY.rx("request.switch"), DIMENSION, QUERY.rx("retain.group"));
    private static final Pattern BINARY = syntax("@0 *(%s) *@1", QUERY.rxGroup("binary"));
    private static final Pattern FILLER =
            LanguageWindow.words(QUERY.rx("filler") + "|" + QUERY.rx("filler.context"));
    private static final Pattern SUM = QUERY.pattern("sum");

    private static final String POSITIVE =
            "(?:%s|%s)".formatted(QUERY.words("predicate.positive"), QUERY.rx("operator.positive"));
    private static final Pattern DIRECT =
            syntax(
                    "^(?:%s)? *%s *(%s|%s|%s) *(.+)$",
                    QUERY.words("predicate.where"),
                    DIMENSION,
                    QUERY.words("predicate.negative"),
                    QUERY.rx("operator.negative"),
                    POSITIVE);
    private static final Pattern VALUE =
            syntax(
                    "^(%s) *(?:%s *%s? *)?(.+)$",
                    Vocabulary.boundary(QUERY.rxGroup("filter")), DIMENSION, POSITIVE);
    private static final Pattern JOINT = QUERY.pattern("member.join");
    private static final Pattern LEAD =
            syntax("^%s(?=%s)", QUERY.words("member.prefix"), QUERY.rx("filter.exclude"));
    private static final Pattern CLEAR =
            syntax(
                    "^(?:%s|%s +[1-9][0-9]{0,2})(?:,? *%s)?$",
                    QUERY.rx("clear.rank"), QUERY.rx("clear.top"), QUERY.rx("clear.order"));

    private static Pattern syntax(String form, String... parts) {
        return Pattern.compile(
                form.formatted((Object[]) parts), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static @Nullable LanguageRequest read(
            String body,
            LanguageCatalog catalog,
            List<String> metrics,
            List<Dimension> dimensions) {
        var measures = catalog.measures(body);
        var slots = mark(body, measures, '@');
        if (slots == null || metrics.size() > 2) {
            return null;
        }
        var fields = catalog.groups(slots, dimensions);
        var words = mark(slots, fields, '#');
        if (words == null || fields.size() > 6) {
            return null;
        }
        if (metrics.isEmpty() && CLEAR.matcher(words.strip()).matches()) {
            return new LanguageRequest(List.of(), List.of(), List.of(), false, null, true);
        }
        String text = words.strip().replaceFirst("^[,、] *", "");
        var change = SWITCH.matcher(text);
        if (metrics.isEmpty() && change.matches()) {
            String group = fields.get(Integer.parseInt(change.group(1))).key();
            return new LanguageRequest(List.of(), List.of(group), List.of(), false, null, false);
        }
        text = withoutPrefix(text);
        Rank order = null;
        var rank = RANK.matcher(text);
        if (rank.find()) {
            int count = Integer.parseInt(rank.group(2));
            if (count > 100) {
                return null;
            }
            order = new Rank(count, QUERY.is("rank.bottom", rank.group(1)));
            text = rank.replaceFirst(" ").strip();
        } else {
            var sort = SORT.matcher(text);
            if (sort.find()) {
                order = new Rank(0, QUERY.is("sort.ascending", sort.group(1)));
                text = sort.replaceFirst(" ").strip();
            }
        }
        List<String> groups = new ArrayList<>();
        var reverse = REVERSE.matcher(text);
        if (order != null && reverse.matches()) {
            groups.add(fields.get(Integer.parseInt(reverse.group(1))).key());
            text = "@0";
        } else {
            var group = GROUP.matcher(text);
            if (group.find()) {
                for (int i = 1; i <= group.groupCount(); i++) {
                    String slot = group.group(i);
                    if (slot != null) {
                        groups.add(fields.get(Integer.parseInt(slot)).key());
                    }
                }
                boolean leading = group.start() == 0;
                text = group.replaceFirst(" ").strip();
                if (leading && !metrics.isEmpty()) {
                    text = LEADING_ACTION.matcher(text).replaceFirst("").strip();
                }
                if (QUERY.is("retain.group", text)) {
                    text = "";
                }
            }
        }
        return finish(text, catalog, metrics, groups, fields, order);
    }

    private static String withoutPrefix(String text) {
        for (int i = 0; i < 3; i++) {
            var prefix = PREFIX.matcher(text);
            if (!prefix.lookingAt()) {
                break;
            }
            text = prefix.replaceFirst("").strip();
        }
        return text;
    }

    private static @Nullable LanguageRequest finish(
            String text,
            LanguageCatalog catalog,
            List<String> metrics,
            List<String> groups,
            List<LanguageCatalog.Mention> fields,
            @Nullable Rank order) {
        boolean ratio = false;
        if (metrics.size() == 2) {
            var binary = BINARY.matcher(text);
            if (!binary.find() || metrics.getFirst().equals(metrics.getLast()) || order != null) {
                return null;
            }
            ratio = QUERY.is("binary.divide", binary.group(1));
            text = binary.replaceFirst(" ");
        } else if (!metrics.isEmpty()) {
            text = text.replace("@0", " ");
        }
        if (SUM.matcher(text).find()) {
            if (metrics.size() != 1 || !summable(catalog, metrics.getFirst())) {
                return null;
            }
            text = SUM.matcher(text).replaceFirst(" ");
        }
        var rest = trim(text);
        if (!rest.isBlank()) {
            var parts = JOINT.split(rest, -1);
            if (parts.length > 2) {
                return null;
            }
            var predicates = new ArrayList<Predicate>();
            for (String part : parts) {
                var condition = predicate(part.strip(), fields);
                if (condition == null
                        || predicates.stream().anyMatch(p -> p.key().equals(condition.key()))) {
                    return null;
                }
                predicates.add(condition);
            }
            return new LanguageRequest(
                    metrics, List.copyOf(groups), List.copyOf(predicates), ratio, order, false);
        }
        return new LanguageRequest(metrics, List.copyOf(groups), List.of(), ratio, order, false);
    }

    private static boolean summable(LanguageCatalog catalog, String key) {
        var model = catalog.model();
        var metric = model.metric(key).orElseThrow();
        var c = model.caliber(metric.defaultCaliber()).orElseThrow();
        var a = c.aggregation();
        return c.additivity() == Additivity.ADDITIVE
                && a != null
                && (a.fn() == AggFunction.SUM || a.fn() == AggFunction.COUNT);
    }

    private static @Nullable Predicate predicate(
            String phrase, List<LanguageCatalog.Mention> fields) {
        phrase = LEAD.matcher(phrase).replaceFirst("");
        var named = DIRECT.matcher(phrase);
        if (named.matches()) {
            String key = fields.get(Integer.parseInt(named.group(1))).key();
            boolean negative =
                    QUERY.is("predicate.negative", named.group(2))
                            || QUERY.is("operator.negative", named.group(2));
            return member(key, named.group(3), negative);
        }
        var value = VALUE.matcher(phrase);
        if (!value.matches()) {
            return null;
        }
        String label = value.group(3).strip();
        boolean negative = QUERY.is("filter.exclude", value.group(1));
        if (value.group(2) != null) {
            return member(fields.get(Integer.parseInt(value.group(2))).key(), label, negative);
        }
        // 省略维度时保留待查状态，不能依靠单个已发布别名提前排除其余实际列。
        return member("", label, negative);
    }

    private static @Nullable Predicate member(String key, String raw, boolean negative) {
        String value = raw.strip();
        if (!LanguageInput.validMember(value)
                || value.length() > 64
                || QUERY.pattern("member.forbidden").matcher(value).find()) {
            return null;
        }
        return new Predicate(key, value, negative);
    }

    private static String trim(String text) {
        String rest = text.strip().replaceAll(" +", " ");
        for (int i = 0; i < 6; i++) {
            rest = rest.replaceFirst("^[,、] *", "").replaceFirst(" *[,、]$", "").strip();
            var filler = FILLER.matcher(rest);
            if (!filler.lookingAt()) {
                break;
            }
            if (QUERY.is("filler.context", filler.group())
                    && !rest.equalsIgnoreCase(filler.group())) {
                break;
            }
            rest = filler.replaceFirst("").strip();
        }
        return rest;
    }

    private static @Nullable String mark(
            String text, List<LanguageCatalog.Mention> hits, char prefix) {
        var marked = new StringBuilder();
        int from = 0;
        int i = 0;
        for (var hit : hits) {
            if (hit.start() < from) {
                return null;
            }
            marked.append(text, from, hit.start()).append(prefix).append(i++);
            from = hit.end();
        }
        return marked.append(text.substring(from)).toString();
    }
}

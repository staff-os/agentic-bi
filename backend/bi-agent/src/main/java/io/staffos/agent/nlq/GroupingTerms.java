package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 分组的否定语义由规则解析和执行前核验共享，不能把用户排除的分组变成输出列。 */
public final class GroupingTerms {
    private static final Vocabulary LEXICON = Vocabulary.of("request");
    static final Pattern ADDITIVE = Pattern.compile("(再|同时|也)按");

    private static final String NEGATIVE =
            "(?:不(?:需要|要|用|必)?|(?:^|(?<=[，,。；;！!?？请]))别|无需)(?:再|另外|单独)?";
    private static final String ACTION = LEXICON.expand("(?:按照?|{{group.split}})");
    private static final Pattern NO_GROUPS =
            Pattern.compile(NEGATIVE + "(?:做)?(?:分组|细分|拆分|拆开)(?:了)?(?:[，,。；;！!?？]|$)");
    private static final Pattern NO_KEY = Pattern.compile(NEGATIVE + ACTION);
    private static final Pattern GROUP_REQUEST =
            Pattern.compile(
                    LEXICON.expand(
                            "(?:分别|逐一)?按照?([\\p{IsHan}A-Za-z0-9_]{1,24}?)(?:{{group.require}})"));
    private static final Pattern CONTRADICTION =
            Pattern.compile(
                    "(?<![不别再需用要必])(?:按照?|各个?|每个|不同|细分|拆分)([\\p{IsHan}A-Za-z0-9]{1,16}?).*?"
                            + NEGATIVE
                            + ACTION
                            + "\\1(?=统计|分组|列出|[，,。；;！!?？]|$)");

    private GroupingTerms() {}

    /** 分组动词只作用于明确点名的维度，不能把另一分句中的筛选列提升为分组。 */
    static boolean onlyFilter(String question, String key, SemanticModel model) {
        var dim = model.dimension(key).orElse(null);
        if (dim == null) {
            return false;
        }
        String text = Vocabulary.normalize(question).replace(" ", "");
        boolean constraint = false;
        for (String label :
                Stream.concat(Stream.of(dim.name()), dim.synonyms().stream()).toList()) {
            String term = Vocabulary.normalize(label).replace(" ", "");
            if (term.length() < 2 || !text.contains(term)) {
                continue;
            }
            String word = Pattern.quote(term);
            if (Pattern.compile(
                            "(?:按照?|各个?|每个?|不同|拆分|细分|分组)[^，,。;；]{0,18}?"
                                    + word
                                    + "(?!为|是|等于|属于|=)|"
                                    + word
                                    + "(?:分组|分别|拆分|细分)")
                    .matcher(text)
                    .find()) {
                return false;
            }
            constraint |= Pattern.compile(word + "(?:为|是|等于|属于|=)").matcher(text).find();
        }
        return constraint;
    }

    static boolean excluded(String question, String name) {
        String text = question.replaceAll("\\s+", "");
        if (!NO_KEY.matcher(text).find()) {
            return false;
        }
        return Pattern.compile(
                        NEGATIVE
                                + ACTION
                                + "(?:[\\p{IsHan}A-Za-z0-9]{1,16}(?:和|与|及|、)){0,4}"
                                + Pattern.quote(name),
                        Pattern.CASE_INSENSITIVE)
                .matcher(text)
                .find();
    }

    static boolean removed(String question, Dimension dimension) {
        return Stream.concat(Stream.of(dimension.name()), dimension.synonyms().stream())
                .filter(label -> !label.isBlank())
                .anyMatch(label ->
                        excluded(question, label) || question.contains("去掉" + label + "分组"));
    }

    public static boolean conflicts(String question, SemanticQuery query, SemanticModel model) {
        String text = question.replaceAll("\\s+", "");
        if (query.dimensions().isEmpty() && !query.detailRows()) {
            var request = GROUP_REQUEST.matcher(text);
            while (request.find()) {
                String label = request.group(1);
                if (!excluded(text, label)
                        && !label.matches(LEXICON.expand("(?:{{group.time}})"))
                        && !label.matches(LEXICON.expand(".*(?:{{group.order}})"))) {
                    return true;
                }
            }
        }
        if (!NO_KEY.matcher(text).find()) {
            return false;
        }
        if (!query.dimensions().isEmpty() && NO_GROUPS.matcher(text).find()) {
            return true;
        }
        return CONTRADICTION.matcher(text).find()
                || query.dimensions().stream()
                        .map(ref -> model.dimension(ref.dimension()))
                        .flatMap(java.util.Optional::stream)
                        .flatMap(d -> Stream.concat(Stream.of(d.name()), d.synonyms().stream()))
                        .filter(label -> !label.isBlank())
                        .anyMatch(label -> excluded(text, label));
    }
}

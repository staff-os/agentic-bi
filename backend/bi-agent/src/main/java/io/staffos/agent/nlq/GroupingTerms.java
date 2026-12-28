package io.staffos.agent.nlq;

import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.SemanticModel;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 分组的否定语义由规则解析和执行前核验共享，不能把用户排除的分组变成输出列。 */
public final class GroupingTerms {
    private static final String NEGATIVE =
            "(?:不(?:需要|要|用|必)?|(?:^|(?<=[，,。；;！!?？请]))别|无需)(?:再|另外|单独)?";
    private static final String ACTION = "(?:按照?|细分|分组|区分|拆分|分解|分列|拆开|划分|分|拆)";
    private static final Pattern NO_GROUPS =
            Pattern.compile(NEGATIVE + "(?:做)?(?:分组|细分|拆分|拆开)(?:了)?(?:[，,。；;！!?？]|$)");
    private static final Pattern NO_KEY = Pattern.compile(NEGATIVE + ACTION);
    private static final Pattern CONTRADICTION =
            Pattern.compile(
                    "(?<![不别再需用要必])(?:按照?|各个?|每个|不同|细分|拆分)([\\p{IsHan}A-Za-z0-9]{1,16}?).*?"
                            + NEGATIVE
                            + ACTION
                            + "\\1(?=统计|分组|列出|[，,。；;！!?？]|$)");

    private GroupingTerms() {}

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

    public static boolean conflicts(String question, SemanticQuery query, SemanticModel model) {
        String text = question.replaceAll("\\s+", "");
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

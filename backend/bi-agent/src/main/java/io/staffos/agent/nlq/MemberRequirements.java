package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 成员列表的数量约束属于原问题，不能因更换解析路径而消失。 */
public final class MemberRequirements {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Pattern COUNT =
            Pattern.compile(
                    "(?<![0-9一二两三四五六七八九十])("
                            + SpokenMembers.NUMBER
                            + ")"
                            + SpokenMembers.CLASSIFIER);
    private static final Pattern POOL =
            Pattern.compile(LEXICON.expand("(?:{{member.merge}})一组[，,]?这?$"));
    private static final Pattern JOINT = Pattern.compile("以及|或者|和|与|及|、|或");
    private static final Pattern INTRO = Pattern.compile(LEXICON.expand("(?:{{member.context}})$"));
    private static final Pattern EXCLUDE = Pattern.compile(".*(?:排除|不含|剔除|去掉|除了?)[^，,；;]*$");

    private static final Pattern PREFIX =
            Pattern.compile(
                    LEXICON.expand(
                                    "^(?:{{member.prefix}}|除了?|{{member.scope}}|[，,]|今天|昨日|昨天|上周末|(?:上上?|这|本|下)个?(?:月|周|季度|年)|(?:20[0-9]{2}年)?[0-9一二三四五六七八九十]{1,3}月份?(?:[0-9一二三四五六七八九十]{1,3}[日号])?)(?:(?<=月|月份)(?:头|前|最后|末尾)")
                            + SpokenMembers.NUMBER
                            + "天)?");

    private MemberRequirements() {}

    /** 仅当显式列举指向本表的完整维度名称，才允许用本表重验跨目录同名词。 */
    public static boolean declares(String text, String name) {
        if (name.isBlank() || !JOINT.matcher(text).find()) {
            return false;
        }
        var count = COUNT.matcher(text);
        while (count.find()) {
            if (text.startsWith(name, count.end())
                    && JOINT.matcher(text.substring(0, count.start())).find()) {
                return true;
            }
        }
        return false;
    }

    public static boolean conflicts(String message, SemanticQuery query, SemanticModel model) {
        String text = message.replaceAll("\\s+", "");
        var count = COUNT.matcher(text);
        while (count.find()) {
            String before = text.substring(0, count.start());
            // 上下界的个数是对数值区间的复述，并非在点名成员。
            if (before.matches(".*[0-9].*(?:至|到|和|与).*[0-9].*包?含这?$")
                    && text.substring(count.end()).matches("(?:数值|端点|金额|边界|值)[?？。]?$")) {
                continue;
            }
            var pooled = POOL.matcher(before);
            boolean one = pooled.find();
            boolean stated = INTRO.matcher(before).find();
            String list = INTRO.matcher(pooled.replaceFirst("")).replaceFirst("");
            String rest = text.substring(count.end());
            if (rest.startsWith("组合")
                    && countsBranches(text, query, TimePhrases.number(count.group(1)))) {
                continue;
            }
            if (!one
                    && !stated
                    && (!JOINT.matcher(list).find()
                            || before.matches(".*(?:前|后|最[高低多小少大]的?|第)$")
                            || model.dimensions().stream().noneMatch(d -> named(rest, d)))) {
                continue;
            }
            // “这三个城市分别”没有点名成员时由全量值域核对，不能拿排名或日期作成员数。
            if (!one && !JOINT.matcher(list).find() && !list.matches(".*[，,].+")) {
                continue;
            }
            int requested = TimePhrases.number(count.group(1));
            if (!one && requested < 2) {
                continue;
            }
            if (one && !query.dimensions().isEmpty()
                    || !matches(query.filters(), model, list, rest, requested, one)) {
                return true;
            }
        }
        return false;
    }

    private static boolean countsBranches(String text, SemanticQuery query, int requested) {
        var tree = query.filters();
        var branches = tree == null ? null : tree.or();
        return branches != null
                && requested == branches.size()
                && SpokenClauses.paired(text)
                && branches.stream().allMatch(b -> b.and() != null && b.leaves().size() == 2);
    }

    private static boolean named(String rest, Dimension d) {
        return rest.startsWith(d.name())
                || d.synonyms().stream().anyMatch(s -> !s.isBlank() && rest.startsWith(s));
    }

    private static boolean shortLabel(String rest, Dimension dim, SemanticModel model) {
        if (rest.isEmpty() || dim.name().length() < 2) {
            return false;
        }
        String suffix = rest.substring(0, 1);
        return dim.name().endsWith(suffix)
                && rest.substring(1).matches(LEXICON.expand("^(?:{{member.sum}}|[，,]|$).*"))
                && model.dimensions().stream()
                                .filter(d -> d.name().endsWith(suffix))
                                .limit(2)
                                .count()
                        == 1;
    }

    private static boolean matches(
            @org.jspecify.annotations.Nullable FilterNode tree,
            SemanticModel model,
            String list,
            String rest,
            int requested,
            boolean one) {
        if (tree == null || requested < 2 || requested > 1000) {
            return false;
        }
        boolean negative = EXCLUDE.matcher(list).matches();
        var children = tree.and();
        var clauses = children == null ? List.of(tree) : children;
        int found = 0;
        for (var filter : clauses) {
            if (!filter.isLeaf()
                    || !(negative ? "not_in" : "in").equals(filter.op())
                    || !(filter.value() instanceof List<?> values)
                    || values.size() != requested) {
                continue;
            }
            var dim = model.dimension(filter.field()).orElse(null);
            if (dim == null || !one && !named(rest, dim) && !shortLabel(rest, dim, model)) {
                continue;
            }
            var wanted = new HashSet<String>();
            for (var value : values) {
                wanted.add(dim.normalize(value.toString()));
            }
            if (wanted.size() != requested || !listed(list, dim, wanted)) {
                continue;
            }
            if (tree.leaves().stream().filter(f -> dim.key().equals(f.field())).count() != 1) {
                return false;
            }
            found++;
        }
        return found == 1;
    }

    private static boolean listed(String list, Dimension dim, Set<String> expected) {
        // 开头可能还有日期和动作，只允许第一个值之前有这些字。其余值逐项核实。
        for (int i = 0; i < 12; i++) {
            String[] words = JOINT.split(list.replace('，', '、').replace(',', '、'), -1);
            if (words.length == expected.size()
                    && java.util.Arrays.stream(words).noneMatch(String::isBlank)) {
                var actual =
                        java.util.Arrays.stream(words)
                                .map(dim::normalize)
                                .collect(java.util.stream.Collectors.toSet());
                if (actual.equals(expected)) {
                    return true;
                }
            }
            var start = PREFIX.matcher(list);
            if (!start.find()) {
                return false;
            }
            list = list.substring(start.end());
        }
        return false;
    }
}

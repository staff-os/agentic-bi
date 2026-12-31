package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 「广东客户的运费」里的客户说明的是筛选对象，不是要按客户拆开。只处理由「客户名称」得来的说法「客户」。 */
final class ObjectNouns {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    /** 出现这些说法时确实要分组或挑选。 */
    private static final Pattern LISTS =
            Pattern.compile(
                    LEXICON.expand(
                            "{{object.question}}|最[高低多少大小好差]|前\\s*[0-9一二两三四五六七八九十]|[Tt][Oo][Pp]"));

    /** 「东院区」「新客户」：分组名称前面还有一个没有解释的字。各、每、按一类引导分组的字除外。 */
    private static final Pattern QUALIFIER =
            Pattern.compile(
                    "(?:^|[^\\p{IsHan}])(?![各每按分哪以从到和与及跟同的在把将对看查给用是为有那这该本某个家位名款支条件所只座台辆些种类据比较较由要问说算求被让]|[0-9一二两三四五六七八九十])\\p{IsHan}$");

    private static final Pattern KIND_OF = Pattern.compile("(\\p{IsHan}{2,})(?:类型|种类|类别|分类|品类)");

    private static final Pattern GROUP_ALIAS = Pattern.compile("(?:各个?|每个|按)(\\p{IsHan})的?");

    private ObjectNouns() {}

    /** 单字别名只在明确的分组位置且紧接已识别指标时生效，避免把普通用字当成维度。 */
    static List<Hit> groupAliases(
            String question, List<Hit> found, SemanticModel model, Scope scope) {
        var slot = GROUP_ALIAS.matcher(question);
        List<Hit> matches = new ArrayList<>(found);
        while (slot.find()) {
            String alias = slot.group(1);
            boolean metric =
                    found.stream()
                            .anyMatch(h ->
                                    h.kind() == SemanticSearch.Kind.METRIC
                                            && question.regionMatches(
                                                    true,
                                                    slot.end(),
                                                    h.matchedText(),
                                                    0,
                                                    h.matchedText().length()));
            if (!metric || found.stream().anyMatch(h -> h.matchedText().startsWith(alias))) {
                continue;
            }
            for (var d : model.forTenant(scope.tenant()).dimensions()) {
                if ((d.name().equals(alias) || d.synonyms().contains(alias))
                        && SemanticSearch.visible(model, d.domain(), scope)
                        && matches.stream()
                                .noneMatch(h ->
                                        h.kind() == SemanticSearch.Kind.DIMENSION
                                                && h.key().equals(d.key()))) {
                    matches.add(
                            new Hit(
                                    SemanticSearch.Kind.DIMENSION,
                                    d.key(),
                                    d.name(),
                                    "",
                                    "synonym",
                                    alias,
                                    true,
                                    1));
                }
            }
        }
        return matches;
    }

    private static boolean object(Hit h, SemanticModel model) {
        return h.kind() == Kind.DIMENSION
                && model.dimension(h.key())
                        .map(d -> d.name().replaceFirst("(?:名称|姓名|全称|名)$", ""))
                        .filter(n -> n.endsWith(h.matchedText()))
                        .isPresent()
                && model.dimension(h.key())
                        .filter(d -> d.name().endsWith(h.matchedText()))
                        .isEmpty();
    }

    /** 「各类设备」「哪种设备」要按「设备类型」分组。已经识别出设备时不处理，对应几个维度时由后续步骤追问。 */
    static List<Hit> kinds(String question, List<Hit> hits, SemanticModel model, Scope scope) {
        List<Hit> out = new ArrayList<>(hits);
        for (Dimension d : model.dimensions()) {
            Matcher name = KIND_OF.matcher(d.name());
            if (!name.matches() || !SemanticSearch.visible(model, d.domain(), scope)) {
                continue;
            }
            Matcher said =
                    Pattern.compile("(?:各|每一?|哪一?|不同)([种类]" + Pattern.quote(name.group(1)) + ")")
                            .matcher(question);
            if (said.find()
                    && hits.stream().noneMatch(h -> h.matchedText().contains(name.group(1)))) {
                String text = said.group(1);
                out.add(
                        new Hit(
                                Kind.DIMENSION,
                                d.key(),
                                d.name(),
                                "",
                                "synonym",
                                text,
                                true,
                                text.length()));
            }
        }
        return out;
    }

    /**
     * 「按剧团常驻城市」是按城市分组，剧团只说明这是谁的城市。两个字段要来自同一张关联表，「按门店品类」仍是两层。别处还单独要求按剧团分组时保留剧团。
     */
    static Set<String> owners(
            String question, List<Hit> hits, List<String> metrics, SemanticModel model) {
        Set<String> out = new LinkedHashSet<>();
        for (Hit owner : hits) {
            if (!object(owner, model)) {
                continue;
            }
            for (Hit of : hits) {
                if (of.kind() == Kind.DIMENSION
                        && !object(of, model)
                        && Pattern.compile(
                                        "按照?"
                                                + Pattern.quote(owner.matchedText())
                                                + "的?"
                                                + Pattern.quote(of.matchedText()),
                                        Pattern.CASE_INSENSITIVE)
                                .matcher(question)
                                .find()
                        && related(owner.key(), of.key(), metrics, model)
                        && !asked(question, owner, hits)) {
                    out.add(owner.key());
                }
            }
        }
        return out;
    }

    /** 「按车队驻地城市和车队」除了修饰城市，还单独要求按车队分组。「车队数」「车队类型」是别的字段，不算。 */
    private static boolean asked(String question, Hit owner, List<Hit> hits) {
        String name = owner.matchedText();
        String rest = question;
        for (Hit h : hits) {
            String text = h.matchedText();
            boolean longerName = text.startsWith(name);
            if (h.key().equals(owner.key()) || !longerName && h.kind() != Kind.DIMENSION) {
                continue;
            }
            String longer =
                    longerName
                            ? Pattern.quote(text)
                            : Pattern.quote(name) + "的?" + Pattern.quote(text);
            rest = Pattern.compile(longer, Pattern.CASE_INSENSITIVE).matcher(rest).replaceAll("#");
        }
        return !GroupingTerms.excluded(question, name)
                && Pattern.compile(
                                LEXICON.expand("(?:{{object.also}})\\s*")
                                        + Pattern.quote(name)
                                        + "(?!数)",
                                Pattern.CASE_INSENSITIVE)
                        .matcher(rest)
                        .find();
    }

    private static boolean related(
            String owner, String of, List<String> metrics, SemanticModel model) {
        List<Dataset> sources =
                metrics.stream()
                        .flatMap(m -> model.datasetsOf(m).stream())
                        .distinct()
                        .flatMap(k -> model.dataset(k).stream())
                        .toList();
        return !sources.isEmpty()
                && sources.stream()
                        .allMatch(ds -> {
                            String table = joined(ds, owner);
                            return table != null && table.equals(joined(ds, of));
                        });
    }

    /** 字段来自哪张关联表。来自主表或算式时返回 null。 */
    private static @Nullable String joined(Dataset ds, String dimension) {
        return ds.fieldForDimension(dimension)
                .map(f -> f.expr())
                .filter(e -> e.matches("\\w+\\.\\w+"))
                .map(e -> e.substring(0, e.indexOf('.')))
                .filter(alias -> !alias.equals(ds.baseAlias()))
                .orElse(null);
    }

    /** 紧挨着筛选值、只起修饰作用的维度。 */
    static Set<String> modifiers(
            String question, List<Hit> hits, SemanticModel model, boolean picksGroups) {
        Set<String> out = new LinkedHashSet<>();
        if (picksGroups || LISTS.matcher(question).find()) {
            return out;
        }
        String s = question.toLowerCase(Locale.ROOT);
        for (Hit h : hits) {
            if (!object(h, model)) {
                continue;
            }
            String noun = h.matchedText().toLowerCase(Locale.ROOT);
            int at = s.indexOf(noun);
            String before = s.substring(0, Math.max(0, at)).replaceFirst("[的类级型\\s]+$", "");
            String after = s.substring(Math.max(0, at) + noun.length()).strip();
            boolean beside =
                    hits.stream()
                            .filter(x -> x.kind() == Kind.DIMENSION_VALUE)
                            .map(x -> x.matchedText().toLowerCase(Locale.ROOT))
                            .anyMatch(v ->
                                    before.endsWith(v)
                                            || before.endsWith(v.replaceFirst("[类级型]$", ""))
                                            || after.startsWith(v));
            if (at >= 0 && beside) {
                out.add(h.key());
            }
        }
        return out;
    }

    /** 「新客户」「大企业」限定了范围却没有对应字段，要还原成未识别的词。 */
    static String qualified(String question, String unread, List<Hit> hits, SemanticModel model) {
        StringBuilder out = new StringBuilder(unread);
        for (Hit h : hits) {
            int at = h.kind() == Kind.DIMENSION ? question.indexOf(h.matchedText()) : -1;
            if (at > 0 && single(unread, at)) {
                out.replace(at, at + h.matchedText().length(), h.matchedText());
            } else if (at > 0 && object(h, model) && follows(question, at, hits)) {
                // 「不同职称医生的费用」说不清是按职称，还是按职称和医生。
                out.replace(at, at + h.matchedText().length(), h.matchedText());
            }
        }
        return out.toString();
    }

    private static boolean follows(String question, int at, List<Hit> hits) {
        String before = question.substring(0, at).replaceFirst("的$", "");
        return hits.stream()
                .anyMatch(h -> h.kind() == Kind.DIMENSION && before.endsWith(h.matchedText()));
    }

    /** 位置 at 前面恰好剩一个没有解释的字。 */
    static boolean single(String unread, int at) {
        return QUALIFIER.matcher(unread.substring(0, at)).find();
    }

    /** 去掉紧跟在取值后面、只重复维度名称的词：「公路运输」「草稿状态」。 */
    static String repeated(String question, String unread, List<Hit> hits, SemanticModel model) {
        StringBuilder out = new StringBuilder(unread);
        String s = question.toLowerCase(Locale.ROOT);
        for (Hit h : hits) {
            if (h.kind() != Kind.DIMENSION_VALUE) {
                continue;
            }
            String name = model.dimension(h.key()).map(d -> d.name()).orElse("");
            String value = h.matchedText().toLowerCase(Locale.ROOT);
            for (int i = s.indexOf(value); i >= 0; i = s.indexOf(value, i + value.length())) {
                int from = i + value.length();
                for (int size = Math.min(name.length(), s.length() - from); size >= 2; size--) {
                    String word = s.substring(from, from + size);
                    if ((name.startsWith(word) || name.endsWith(word))
                            && out.substring(from, from + size).equalsIgnoreCase(word)) {
                        Conditions.blank(out, from, from + size);
                        break;
                    }
                }
            }
        }
        return out.toString();
    }

    /** 去掉只说明「一条记录属于谁」的词：指标所在表按患者去重计数时，「自费患者的总费用」与「自费的总费用」相同。 */
    static String people(String unread, Set<String> nouns) {
        StringBuilder out = new StringBuilder(unread);
        for (Leftover.Word w : Leftover.words(unread)) {
            if (nouns.contains(w.text())) {
                Matcher m = Pattern.compile(Pattern.quote(w.text())).matcher(unread);
                if (m.find(w.at())) {
                    Conditions.blank(out, m.start(), m.end());
                }
            }
        }
        return out.toString();
    }
}

package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 以日期、句法连接词和准确的目录词作为边界。值域查到一个子串并不能证明用户说的是这个成员。 */
final class RequestedMember {
    private static final Vocabulary LEXICON = Vocabulary.of("requirements");

    private static final String NUMBER = "[0-9一二两三四五六七八九十]{1,4}";
    private static final Pattern PREFIX =
            Pattern.compile(
                    LEXICON.expand(
                                    "^(?:{{value.polite}}|查一?下|{{value.command}}|(?:仅仅?|只|单)(?:{{value.action}})|(?:改|换)(?:{{value.link}})|{{value.operator}}|除了?|{{value.prefix}}|各个?|每个?|上周末|(?:上上?|这|本|下)个?(?:周|月份?|季度|年)|{{value.temporal}}")
                            + NUMBER
                            + "天|(?:过去|最近)"
                            + NUMBER
                            + "天|"
                            + NUMBER
                            + "(?:月份?|[年日号])|月份|[，,；;：:。、!?？！=《（(])");
    private static final Pattern WORD = Pattern.compile("[\\p{IsHan}a-zA-Z0-9_\\-]{1,24}$");
    private static final Pattern JOIN =
            Pattern.compile(LEXICON.expand("(?:{{value.join}}|，|,|、|；|;|：|:|=)$"));

    private RequestedMember() {}

    static @Nullable String longer(
            String text,
            String member,
            Dimension dimension,
            SemanticQuery query,
            SemanticModel model) {
        if (member.length() < 2 || text.length() > 512) {
            return null;
        }
        int at = text.indexOf(member);
        if (at <= 0 || text.indexOf(member, at + member.length()) >= 0) {
            return null;
        }
        String before = text.substring(0, at);
        String after = text.substring(at + member.length());
        if (JOIN.matcher(before).find() || before.endsWith(dimension.name())) {
            return null;
        }
        var names = known(query, model);
        // 业务名词可直接紧贴指标。准确的目录词同样能界定右端，不需要依赖分隔符。
        if (!after.matches("^(?:的|[，,、；;。？?]|和|与|或|以及|跟|$).*")
                && names.stream().noneMatch(after::startsWith)) {
            return null;
        }
        if (names.stream().anyMatch(before::endsWith)) {
            return null;
        }
        var part = WORD.matcher(before);
        if (!part.find()) {
            return null;
        }
        String rest = part.group();
        for (int i = 0; i < 12 && !rest.isEmpty(); i++) {
            var prefix = PREFIX.matcher(rest);
            if (prefix.find()) {
                rest = rest.substring(prefix.end());
                continue;
            }
            String current = rest;
            var hit =
                    names.stream()
                            .filter(current::startsWith)
                            .max(java.util.Comparator.comparingInt(String::length))
                            .orElse(null);
            if (hit == null) {
                break;
            }
            rest = rest.substring(hit.length());
        }
        if (rest.isEmpty()
                || acts(rest, query, model)
                || rest.length() > 10
                || rest.matches(LEXICON.expand(".*(?:{{value.period}}|[0-9]天).*"))) {
            return null;
        }
        String full = rest + member;
        if (dimension.normalize(full).equals(member)) {
            return null;
        }
        return full;
    }

    /** 「走专线」「多少元」「安装」说的是动作或计量，不属于名称。 */
    private static boolean acts(String prefix, SemanticQuery query, SemanticModel model) {
        if (LEXICON.is("value.carrier", prefix)) {
            return true;
        }
        for (var ref : query.metrics()) {
            var m = model.metric(ref.metric()).orElse(null);
            if (m == null) {
                continue;
            }
            String unit = SpokenMetrics.unit(m);
            if (!unit.isBlank() && prefix.matches(".*(?:几|多少)" + Pattern.quote(unit))) {
                return true;
            }
            String action = m.name().replaceFirst(LEXICON.expand("(?:{{value.measure}})$"), "");
            if (action.length() >= 2 && prefix.equals(action) && !action.equals(m.name())) {
                return true;
            }
        }
        return false;
    }

    /** 范围介词必须接在可核实的目录名词之后。单独一个方位字仍可能是新名称的一部分。 */
    private static void includeScope(List<String> words, String label) {
        if (label.length() >= 2) {
            words.add(label + "里");
            words.add(label + "中");
            words.add(label + "内");
        }
    }

    private static List<String> known(SemanticQuery query, SemanticModel model) {
        var words = new ArrayList<String>();
        for (var ref : query.metrics()) {
            model.metric(ref.metric())
                    .ifPresent(m -> {
                        words.add(m.name());
                        words.addAll(m.synonyms());
                        String noun = m.name().replaceFirst("(?:数量|数)$", "");
                        if (!noun.equals(m.name())) {
                            includeScope(words, noun);
                        }
                    });
            for (var key : model.datasetsOf(ref.metric())) {
                model.dataset(key)
                        .ifPresent(ds -> {
                            words.add(ds.name());
                            includeScope(words, ds.name());
                        });
            }
        }
        for (var ref : query.dimensions()) {
            model.dimension(ref.dimension())
                    .ifPresent(d -> {
                        words.add(d.name());
                        words.addAll(d.synonyms());
                    });
        }
        var predicate = query.filters();
        if (predicate != null) {
            for (var f : predicate.leaves()) {
                var d = model.dimension(f.field()).orElse(null);
                if (d == null) {
                    continue;
                }
                words.add(d.name());
                includeScope(words, d.name());
                words.addAll(d.synonyms());
                var v = f.value();
                if (v instanceof String value) {
                    String subject =
                            d.name().replaceFirst(LEXICON.expand("(?:{{value.dimension}})$"), "");
                    if (subject.length() >= 2 && !subject.equals(d.name())) {
                        words.add(value + subject);
                        words.add(d.text(value) + subject);
                    }
                    words.add(value);
                    words.add(d.text(value));
                } else if (v instanceof List<?> items) {
                    for (Object item : items) {
                        if (item instanceof String value) {
                            words.add(value);
                            words.add(d.text(value));
                        }
                    }
                }
            }
        }
        return words.stream().filter(w -> w.length() >= 2).distinct().toList();
    }
}

package io.staffos.evolution;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spots statements that should change the semantic layer:
 *
 * <ul>
 *   <li>"GMV 以后不含线下渠道" → a caliber change: exclude a dimension value from a metric.
 *   <li>"华东一区就是华东" → a new alias for a dimension value.
 * </ul>
 */
public final class SettlementDetector {
    private static final Vocabulary LEXICON = Vocabulary.of("governance");

    private static final Pattern EXCLUDE =
            Pattern.compile(LEXICON.expand("({{settlement.exclude}})"));
    private static final Pattern ALIAS =
            Pattern.compile(
                    "[「\"']?([\\p{IsHan}A-Za-z0-9]{2,12})[」\"']?\\s*(?:就是|即|指的是|也叫|等同于)\\s*[「\"']?([\\p{IsHan}A-Za-z0-9]{2,12})");
    private final SemanticSearch search = new SemanticSearch();

    /** A detected proposal. */
    public record Detected(CardType type, String title, Map<String, Object> proposal) {}

    public List<Detected> detect(String message, SemanticModel model, Scope scope) {
        List<Detected> out = new ArrayList<>();
        List<Hit> hits = search.mentions(model, message, scope);
        Matcher ex = EXCLUDE.matcher(message);
        if (ex.find()) {
            List<Hit> metrics =
                    hits.stream().filter(h -> h.kind() == SemanticSearch.Kind.METRIC).toList();
            List<Hit> values =
                    hits.stream()
                            .filter(h -> h.kind() == SemanticSearch.Kind.DIMENSION_VALUE)
                            .filter(h -> message.indexOf(h.matchedText()) > ex.start())
                            .toList();
            if (metrics.size() == 1 && !values.isEmpty()) {
                Hit m = metrics.get(0);
                Hit v = values.get(0);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("metric", m.key());
                p.put("dimension", v.key());
                p.put("op", "ne");
                p.put("value", v.value());
                out.add(
                        new Detected(
                                CardType.METRIC_CALIBER,
                                m.name() + " 口径剔除" + v.name() + "「" + v.value() + "」",
                                p));
            }
        }
        Matcher al = ALIAS.matcher(message);
        if (al.find()) {
            String alias = al.group(1);
            String target = al.group(2);
            for (Dimension d : model.dimensions()) {
                if (!SemanticSearch.visible(model, d.domain(), scope)) {
                    continue;
                }
                var value = d.findValue(target);
                if (value.isPresent() && d.findValue(alias).isEmpty()) {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("dimension", d.key());
                    p.put("value", value.get().value());
                    p.put("alias", alias);
                    out.add(
                            new Detected(
                                    CardType.DIMENSION_VALUE_ALIAS,
                                    d.name() + "「" + value.get().value() + "」新增别名「" + alias + "」",
                                    p));
                    break;
                }
            }
        }
        return out;
    }
}

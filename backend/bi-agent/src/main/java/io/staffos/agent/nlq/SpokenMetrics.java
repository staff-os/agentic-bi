package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** 在一份可见目录内按量词生成简称。一个短语对应多个指标时保留全部候选。 */
record SpokenMetrics(List<Metric> metrics, Predicate<Metric> isCount, Predicate<Metric> plain) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    Map<String, List<Metric>> names() {
        Map<String, List<Metric>> all = new LinkedHashMap<>();
        for (Metric m : metrics) {
            add(all, m.name(), m);
            for (String name : m.synonyms()) {
                add(all, name, m);
            }
            String name = m.name();
            if (("元".equals(m.unit()) || "CNY".equals(m.unit()))
                    && name.matches(".*(?:费用|金额|款|金)$")) {
                add(all, name + "总额", m);
            }
            if (name.endsWith("金额") || name.endsWith("重量")) {
                String stem = name.substring(0, name.length() - 2);
                if (stem.length() >= 2) {
                    add(all, stem, m);
                }
            }
            if (!isCount.test(m) && plain.test(m)) {
                addActions(all, m);
            }
            quantified(all, m, name);
            if (isCount.test(m)) {
                countNames(all, m);
            }
        }
        return all;
    }

    /** 量词有明确的指标单位作依据才生成简称。共享动作、单位时保留所有解释。 */
    private static void quantified(Map<String, List<Metric>> names, Metric metric, String name) {
        var unit = unit(metric);
        if (unit.isBlank()) {
            return;
        }
        var action = action(name, unit);
        for (String how : LEXICON.terms("amount.ask")) {
            add(names, name + how + unit, metric);
            if (action.length() >= 2 && !action.equals(name)) {
                add(names, action + how + unit, metric);
                add(names, action + "了" + how + unit, metric);
            }
        }
    }

    static String unit(Metric metric) {
        return "CNY".equals(metric.unit()) ? "元" : metric.unit();
    }

    /** 只有表达的收支方向和已选货币指标一致时才把动词作为该指标的说明。 */
    static String monetaryAction(String text, Metric metric) {
        if (!"元".equals(unit(metric))) {
            return text;
        }
        var name = metric.name();
        String action;
        if (name.matches(".+(?:费|费用|支出|成本|开销)")) {
            action = "(?:花费?|支出|耗费|用掉)";
        } else if (name.matches(".+(?:收入|进账|收款)")) {
            action = "(?:收取?|收到|入账)";
        } else {
            return text;
        }
        return text.replaceFirst("(?:一共|总共|共计|合计|共)?" + action + "了?(?=多少|多少钱|几元|$)", "");
    }

    /** 动作和量词中间可以有限定值。只消费动作，剩余文字由维度和单位校验逐项核对。 */
    void qualifiedActions(String text, Map<String, List<Metric>> names) {
        for (var m : metrics) {
            String measure = unit(m);
            if (isCount.test(m) || measure.isBlank() || !text.endsWith("多少" + measure)) {
                continue;
            }
            String stem = action(m.name(), measure);
            if (stem.length() >= 2 && !stem.equals(m.name()) && text.contains(stem + "的")) {
                add(names, stem + "的", m);
            }
        }
    }

    static String action(String name, String unit) {
        return name.replaceFirst(
                "(?:"
                        + java.util.regex.Pattern.quote(unit)
                        + "数|数量|金额|重量|(?<=\\p{IsHan}{2})\\p{IsHan}数|量)$",
                "");
    }

    /** 只有业务名称或正式别名支持的动作才能和指标单位组合。 */
    private void addActions(Map<String, List<Metric>> all, Metric metric) {
        String unit = unit(metric);
        if (unit.isBlank()) {
            return;
        }
        var labels = RecordLanguage.names(metric);
        for (String verb : RecordLanguage.activities(labels.toArray(String[]::new))) {
            for (String amount : RecordLanguage.WORDS.terms("counter.action")) {
                add(all, verb + amount + unit, metric);
                add(all, verb + "了" + amount + unit, metric);
            }
            if (unit.equals("元")) {
                add(all, verb + "了多少钱", metric);
                add(all, verb + "多少钱", metric);
            }
        }
    }

    private void countNames(Map<String, List<Metric>> names, Metric m) {
        String unit = m.unit();
        for (var noun : RecordLanguage.nouns(m)) {
            for (var how : LEXICON.terms("count.ask")) {
                add(names, noun + how, m);
                if (!unit.isBlank()) {
                    add(names, noun + how + unit, m);
                }
            }
            if (unit.isBlank()) {
                continue;
            }
            for (var how : RecordLanguage.WORDS.terms("counter.action")) {
                add(names, noun + "有" + how + unit, m);
                add(names, how + unit + noun, m);
                add(names, "有" + how + noun, m);
            }
        }
    }

    private static void add(Map<String, List<Metric>> words, String name, Metric m) {
        if (name.length() >= 2 && !LEXICON.terms("name.generic").contains(name)) {
            words.computeIfAbsent(name, k -> new ArrayList<>()).add(m);
        }
    }
}

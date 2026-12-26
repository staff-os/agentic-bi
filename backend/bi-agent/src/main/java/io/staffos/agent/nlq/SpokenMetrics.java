package io.staffos.agent.nlq;

import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** 在一份可见目录内按量词生成简称。一个短语对应多个指标时保留全部候选。 */
record SpokenMetrics(List<Metric> metrics, Predicate<Metric> isCount) {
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
            if (name.equals("采收重量") && "公斤".equals(m.unit())) {
                add(all, "采了多少公斤", m);
            }
            if (name.endsWith("金额") || name.endsWith("重量")) {
                String stem = name.substring(0, name.length() - 2);
                if (stem.length() >= 2) {
                    add(all, stem, m);
                }
                if (name.endsWith("重量") && "公斤".equals(m.unit())) {
                    add(all, stem + "了多少公斤", m);
                    add(all, stem + "多少公斤", m);
                }
            }
            addSales(all, m, name);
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
        for (String how : List.of("多少", "有多少", "是多少", "几")) {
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

    private void addSales(Map<String, List<Metric>> all, Metric m, String name) {
        if ("份数".equals(name) && "份".equals(m.unit())) {
            for (String s : List.of("卖出的份数", "卖了多少份", "卖出多少份", "卖出的数量")) {
                add(all, s, m);
            }
        }
        if ("订单数".equals(name) && "单".equals(m.unit())) {
            add(all, "卖了多少单", m);
            add(all, "有多少订单", m);
        }
        if ("CNY".equals(m.unit()) && m.synonyms().contains("成交额")) {
            add(all, "成交了多少钱", m);
            add(all, "卖了多少钱", m);
        }
    }

    private void countNames(Map<String, List<Metric>> names, Metric m) {
        var noun = m.name().replaceFirst("(?:数量|数)$", "");
        if (noun.length() < 2) {
            return;
        }
        for (var how : List.of("有多少", "有几个", "一共有多少", "多少", "的数量", "个数", "数量", "总数")) {
            add(names, noun + how, m);
            if (m.unit() != null && !m.unit().isEmpty()) {
                add(names, noun + how + m.unit(), m);
            }
        }
        if (noun.endsWith("合同")) {
            for (String term : List.of("合同有多少份", "签了几份合同", "签了多少份合同", "合同有几份", "新起租的合同有多少份")) {
                add(names, term, m);
            }
        }
        if (noun.contains("通话") && "通".equals(m.unit())) {
            for (String term :
                    List.of("电话有多少通", "电话有几通", "接了多少通", "接了多少通电话", "各打来多少通电话", "打来多少通电话")) {
                add(names, term, m);
            }
        }
        if (noun.endsWith("记录")) {
            add(names, "记录有几条", m);
        }
    }

    private static void add(Map<String, List<Metric>> words, String name, Metric m) {
        if (name.length() >= 2 && !List.of("金额", "数量", "记录", "订单", "总数").contains(name)) {
            words.computeIfAbsent(name, k -> new ArrayList<>()).add(m);
        }
    }
}

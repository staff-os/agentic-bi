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
            if (isCount.test(m)) {
                countNames(all, m);
            }
        }
        return all;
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
        for (var how : List.of("有多少", "有几个", "一共有多少", "多少", "的数量")) {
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

package io.staffos.agent.nlq;

import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 均值口语的对象、度量与量词必须有元数据支持。 */
final class AverageWords {
    private AverageWords() {}

    /** 只有已绑定的记录名或计数量词能限定每条平均，不能拿任意对象数作分母。 */
    static String perRecord(String text, RecordTable table, Metric records) {
        var units = new ArrayList<String>(table.nouns());
        for (var noun : table.nouns()) {
            units.add("个" + noun);
        }
        if (!records.unit().isBlank()) {
            units.add(records.unit());
            for (var noun : table.nouns()) {
                units.add(records.unit() + noun);
            }
        }
        String unit =
                units.stream()
                        .distinct()
                        .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                        .map(Pattern::quote)
                        .collect(java.util.stream.Collectors.joining("|"));
        var phrase =
                Pattern.compile(
                                "^(.*?)(?:平均每(?:"
                                        + unit
                                        + ")|每(?:"
                                        + unit
                                        + ")的?平均|单(?:"
                                        + unit
                                        + ")平均)(?:的|花费了?|花了|用掉|消耗了?)?(?:多少)?(.+)$")
                        .matcher(text);
        return phrase.matches() ? phrase.group(1) + "平均" + phrase.group(2) : text;
    }

    static @Nullable String prefix(String text, RecordTable.Measure f) {
        for (String name : f.names()) {
            var alternatives = new ArrayList<String>();
            alternatives.add(name);
            if (f.unit().equals("秒") || f.unit().equals("分钟")) {
                alternatives.add(name + "时间");
                alternatives.add(name + "耗时");
                if (name.endsWith(f.unit())) {
                    alternatives.add(name + "数");
                }
                if (text.contains(name + "平均耗时")) {
                    text = text.replace(name + "平均耗时", "平均" + name + "耗时");
                }
            }
            if (f.unit().equals("天") && name.endsWith("期")) {
                alternatives.add(name.substring(0, name.length() - 1));
            }
            for (String alias : alternatives) {
                String end =
                        f.unit().isBlank() ? "" : "(?:(?:多少|几)" + Pattern.quote(f.unit()) + ")?";
                var m =
                        Pattern.compile(
                                        "(?:平均"
                                                + Pattern.quote(alias)
                                                + (alias.endsWith(f.unit()) && !f.unit().isEmpty()
                                                        ? "(?:数)?"
                                                        : "")
                                                + "|"
                                                + Pattern.quote(alias)
                                                + "平均(?:数)?)"
                                                + end
                                                + "$")
                                .matcher(text);
                if (m.find()) {
                    return text.substring(0, m.start());
                }
            }
        }
        return null;
    }
}

package io.staffos.app.eval.unfamiliar;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一道题和它的标准答案。
 *
 * @param key 业务库/编号
 * @param category 类别
 * @param turns 每轮问题，只给最后一轮评分
 * @param rule 比对方式
 * @param sql 在原始表上执行的标准答案，应澄清的题可以为空
 * @param clarifiable 澄清也算正确
 */
record BlindQuestion(
        String key,
        String category,
        List<String> turns,
        Rule rule,
        String sql,
        boolean clarifiable) {
    enum Rule {
        /** 行数一致，且每行包含全部标准值。 */
        ROWS,
        /** 第一行包含标准值。 */
        FIRST,
        /** 分组名称的集合一致。 */
        NAMES,
        /** 返回明细，行数一致。 */
        DETAIL
    }

    private static final Map<Character, String> CATEGORIES = new LinkedHashMap<>();
    private static final Map<String, LocalDate[]> DATES = new LinkedHashMap<>();

    static {
        CATEGORIES.put('m', "指标与时间");
        CATEGORIES.put('g', "分组排名");
        CATEGORIES.put('e', "实体与编码");
        CATEGORIES.put('s', "状态与取值");
        CATEGORIES.put('r', "比例与计算");
        CATEGORIES.put('t', "连续变化");
        CATEGORIES.put('c', "复杂条件");
        CATEGORIES.put('j', "跨表");
        CATEGORIES.put('f', "多轮追问");
        CATEGORIES.put('d', "明细");
        CATEGORIES.put('x', "应澄清");
        range("@ytd", "2026-01-01", "2026-12-15");
        range("@ylm", "2025-11-01", "2025-11-30");
        range("@n30", "2026-11-15", "2026-12-14");
        // 冻结题约定的滚动周期，包含业务今天。新业务按自身配置决定默认范围。
        range("@d30", "2026-11-16", "2026-12-15");
        range("@n7", "2026-12-08", "2026-12-14");
        range("@m6", "2026-06-01", "2026-11-30");
        range("@lw", "2026-12-07", "2026-12-13");
        range("@pw", "2026-11-30", "2026-12-06");
        range("@yd", "2026-12-14", "2026-12-14");
        range("@tm", "2026-12-01", "2026-12-15");
        range("@lm", "2026-11-01", "2026-11-30");
        range("@pm", "2026-10-01", "2026-10-31");
        range("@lq", "2026-07-01", "2026-09-30");
        range("@tq", "2026-10-01", "2026-12-15");
    }

    private static void range(String token, String from, String to) {
        DATES.put(token, new LocalDate[] {LocalDate.parse(from), LocalDate.parse(to)});
    }

    static List<String> categories() {
        return List.copyOf(CATEGORIES.values());
    }

    static List<BlindQuestion> parse(List<String> lines) {
        List<BlindQuestion> out = new ArrayList<>();
        String database = "";
        for (String line : lines) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("@")) {
                database = line.substring(1).strip();
                continue;
            }
            String[] parts = line.split("\\|", 3);
            out.add(of(database, parts[0], List.of(parts[1].split(">>")), parts[2].strip()));
        }
        return out;
    }

    private static BlindQuestion of(String db, String id, List<String> turns, String answer) {
        Rule rule = Rule.ROWS;
        boolean clarifiable = false;
        String sql = answer;
        boolean marked = true;
        while (marked && !sql.isEmpty()) {
            switch (sql.charAt(0)) {
                case '!' -> clarifiable = true;
                case '^' -> rule = Rule.FIRST;
                case '~' -> rule = Rule.NAMES;
                case '#' -> rule = Rule.DETAIL;
                default -> marked = false;
            }
            if (marked) {
                sql = sql.substring(1);
            }
        }
        for (var date : DATES.entrySet()) {
            sql =
                    sql.replace(
                            "d " + date.getKey(),
                            "d between date '"
                                    + date.getValue()[0]
                                    + "' and date '"
                                    + date.getValue()[1]
                                    + "'");
        }
        String category = CATEGORIES.get(id.charAt(0));
        return new BlindQuestion(db + "/" + id, category, turns, rule, sql, clarifiable);
    }
}

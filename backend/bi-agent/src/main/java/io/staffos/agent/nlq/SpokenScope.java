package io.staffos.agent.nlq;

import java.util.regex.Pattern;

/** 所有解析路径在执行前共享的范围校验。 */
public final class SpokenScope {
    private SpokenScope() {}

    /** 成对条件不允许退化成各字段各自多选，否则会查询未指定的组合。 */
    public static boolean lostPairs(String message, io.staffos.query.protocol.SemanticQuery query) {
        if (!SpokenClauses.paired(message)) {
            return false;
        }
        var filter = query.filters();
        var branches = filter == null ? null : filter.or();
        if (branches == null || branches.size() != 2) {
            return true;
        }
        var first = branches.getFirst().and();
        var second = branches.getLast().and();
        if (first == null || second == null || first.size() != 2 || second.size() != 2) {
            return true;
        }
        for (int i = 0; i < 2; i++) {
            var a = first.get(i);
            var b = second.get(i);
            if (!"eq".equals(a.op())
                    || !"eq".equals(b.op())
                    || !java.util.Objects.equals(a.field(), b.field())) {
                return true;
            }
        }
        return java.util.Objects.equals(first.getFirst().field(), first.getLast().field());
    }

    /** 各组内部的子集比例与一组占全部的份额使用不同分母。 */
    public static boolean withinEachGroup(String question) {
        return question.matches(
                ".*(?:每|各|按)[^，,。？?]{1,20}(?:各自|自己)的?[^，,。？?]{1,24}(?:里|中)[，,]?.{1,24}占.*");
    }

    /** 只引用提问里的未决词段。没有匹配到指标并不能证明某个字段存在或不存在。 */
    static String missingMeasure(String question) {
        String lead = "没有识别到要看的指标。";
        if (question.contains("单价") && question.matches(".*(?:相加|合计|求和|加总).*")) {
            return lead + "单价直接相加通常没有明确含义。你要看平均单价，还是按数量计算总金额？";
        }
        if (question.contains("单价") && question.matches(".*每.{1,5}[0-9].*")) {
            return lead + "请确认单价对应的计价单位和数值范围，或选择已核实计价单位的指标。";
        }
        var title = Pattern.compile("《([^《》]{1,32})》").matcher(question);
        if (title.find()) {
            return lead + "请说明要按哪个字段筛选《" + title.group(1) + "》，以及要统计的数量指标。";
        }
        String body = question.replaceFirst("^.*?(?:昨天|昨日|上周|上个?月|[0-9一二三四五六七八九十]{1,3}月份?)的?", "");
        var per = Pattern.compile("([一-龥]{2,16})人均").matcher(body);
        if (per.find()) {
            return lead + "要计算「" + per.group(1) + "」的人均值，请说明统计哪项指标、按什么标识去重。";
        }
        var by =
                Pattern.compile("(?:按照?|每个|每一位|各个)([^，,。？！]{1,24}?)(?:汇总|分组|统计|分别|(?=.{2}了几.))")
                        .matcher(body);
        if (by.find()) {
            return lead + "无法确认「" + by.group(1) + "」对应的分组，请说明分组字段和要汇总的指标。";
        }
        var rate = Pattern.compile("([^，,。？！]{1,18}率)(?:有多高|是多少|多少|如何)?[？?。]?$").matcher(body);
        if (rate.find()) {
            return lead + "请说明「" + rate.group(1) + "」的分子、分母和统计范围，或选择已发布的指标。";
        }
        return "没有识别到要看的指标，你想看哪个指标？";
    }
}

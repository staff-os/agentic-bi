package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import java.util.regex.Pattern;

/** 所有解析路径在执行前共享的范围校验。 */
public final class SpokenScope {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final String ASK_METRIC = "没有识别到要看的指标，你想看哪个指标？";

    private static final Pattern MEASURED_ACTION =
            Pattern.compile("([\\p{IsHan}]{1,16}?了?)(?=(?:多少|几)(?:单|钱|笔|件|元))");
    private static final Pattern CONVERSION =
            Pattern.compile("[\\p{IsHan}]{1,12}有?(?:多少|几成)(?:变成|转成|转化为|成为)了?[\\p{IsHan}]{1,12}");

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

    static @org.jspecify.annotations.Nullable String unknownMeasure(
            String question, RuleBasedQuestionParser.Mentions m) {
        if (!m.metrics().isEmpty()
                || m.range() == null && m.dims().isEmpty() && m.filters().isEmpty()
                || m.said().calc().calc() != null
                || m.said().conditions().unclear() != null
                || Leftover.leftOut(question, m.said().unread()) != null
                || Leftover.computed(m.said().unread(), m.said().compare() != null) != null) {
            return null;
        }
        String hint = missingMeasure(question);
        // “按品类拆开”已有唯一分组时，可以改选指标；不能让指标选择覆盖其他专门的澄清。
        if (!ASK_METRIC.equals(hint)
                && !(hint.contains("分组") && !m.dims().isEmpty())
                && !hint.contains("分子、分母和统计范围")) {
            return null;
        }
        return measureWord(question, m.said().unread());
    }

    private static @org.jspecify.annotations.Nullable String measureWord(
            String question, String unread) {
        var words = Leftover.words(unread);
        if (words.isEmpty()) {
            return null;
        }
        String word = words.getFirst().text();
        // 动作与量词相连时仅改动作，保留“几单”“多少钱”等，交给计量校验再次核对。
        int at = words.getFirst().at();
        var action = MEASURED_ACTION.matcher(unread).region(at, unread.length());
        boolean measured = words.size() == 1 && action.lookingAt();
        boolean conversion = false;
        if (measured) {
            word = action.group();
        } else if (words.size() == 2) {
            int end = words.getLast().at() + words.getLast().text().length();
            word = unread.substring(at, end);
            conversion = CONVERSION.matcher(word).matches();
            if (!conversion) {
                return null;
            }
        } else if (words.size() != 1) {
            return null;
        }
        if (question.indexOf(word) != words.getFirst().at()
                || question.indexOf(word) != question.lastIndexOf(word)
                || !word.matches("[\\p{IsHan}]{1,32}")
                || word.matches(LEXICON.expand(".*(?:[的和与及或且不未非无仅只没]|{{row.sensitive}}).*"))
                || QueryRequirements.wouldDrop(word, "")) {
            return null;
        }
        // 保留原句中位于指标前后的所有实词。仅当剩余片段像一个独立指标时才允许改问。
        return measured
                        || conversion
                        || word.matches(LEXICON.expand("(?:.+[量数额值款货费率]|.*(?:{{scope.measure}}))"))
                        || word.matches("[卖买退]|.+(?:卖出|售出)")
                ? word
                : null;
    }

    /** 只引用提问里的未决词段。没有匹配到指标并不能证明某个字段存在或不存在。 */
    static String missingMeasure(String question) {
        String lead = "没有识别到要看的指标。";
        var missing = ClarificationDetails.subject(question);
        if (missing != null) {
            return lead + missing;
        }
        if (question.matches(LEXICON.expand(".*(?:{{scope.empty}}).*"))) {
            return lead + "要核对哪个原始字段的缺失记录？请说明字段名和要统计的记录对象。空值和数值 0 分开统计。";
        }
        if (question.matches(".*(?:去重|不重复|(?:几|多少)[位名个家户]?(?:不同|独立|唯一)).*")) {
            return lead + "按哪个身份标识去重？请确认对象和对应的唯一标识，不能用记录笔数代替不同对象的数量。";
        }
        if (question.matches(LEXICON.expand(".*(?:{{scope.free}}).*"))) {
            return lead + "请说明用哪个状态字段或已确认的业务口径判断这类记录。金额为零不能单独证明发生了这种业务事件。";
        }
        if (question.matches(".*(?:之后又|随后又?|后来又?|先.+再).*(?:退|取消|撤销|恢复).*")) {
            return lead + "请确认前后事件的时间字段和关联标识。只比较数值不能确定先后顺序。";
        }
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
        return ASK_METRIC;
    }
}

package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 只使用用户在本轮明说的短语，说明还缺哪一类证据。不能借澄清披露目录或取值。 */
public final class ClarificationDetails {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final String TERM = "([\\p{IsHan}a-zA-Z0-9_-]{1,20}?)";
    private static final Pattern IDENTITY = Pattern.compile("(?:按照?|根据|基于)" + TERM + "(?:来)?去重");
    private static final Pattern GROUP =
            Pattern.compile(
                    LEXICON.expand("(?:{{clarify.people}})")
                            + TERM
                            + LEXICON.expand("(?:{{clarify.group}})"));
    private static final Pattern TARGET =
            Pattern.compile("最[高低多少大小长短]的" + TERM + "(?:有哪些|是谁|是哪个)?[？?。]?$");
    private static final Pattern RELATED =
            Pattern.compile(
                    "(?:对应|关联|匹配)(?:了|到)?(?:哪些|哪一?个|哪几项|哪条)?" + TERM + "(?:编号|代码|标识|清单|记录)[？?。]?$");
    private static final Pattern STATE =
            Pattern.compile("(?:遭到|被|标记为|状态变成|状态改为)" + TERM + "(?:的记录|的有多少|的有哪些|的数量)?[？?。]?$");
    private static final Pattern SIZE =
            Pattern.compile(
                    "(?:这|那|上述|共)?(" + SpokenMembers.NUMBER + SpokenMembers.CLASSIFIER + ")");

    private ClarificationDetails() {}

    static @Nullable String subject(String text) {
        if (text.length() > 512) {
            return null;
        }
        var id = IDENTITY.matcher(text);
        if (id.find()) {
            return "请确认「" + id.group(1) + "」使用哪个身份标识去重，以及去重范围。不能按记录条数代替独立对象数。";
        }
        var related = RELATED.matcher(text);
        if (related.find()) {
            return "请确认「" + related.group(1) + "」与原记录的关联键和适用范围。仅凭名称不能确定对应关系。";
        }
        var status = STATE.matcher(text);
        if (status.find()) {
            return "请说明用哪个状态字段或事件判断「" + status.group(1) + "」，以及采用哪一个日期。";
        }
        var group = GROUP.matcher(text);
        if (group.find()) {
            return "要按「" + group.group(1) + "」分组，请确认用于区分各组的字段，以及要统计的指标。";
        }
        var target = TARGET.matcher(text);
        if (target.find()) {
            return "请说明「" + target.group(1) + "」对应的分组字段、排名指标和范围。";
        }
        if (text.matches(LEXICON.expand(".*(?:{{clarify.stock}}).*"))
                && text.matches(".*(?:相加|总和|求和|累计|加总).*")) {
            return "请说明采用哪一天的期末结余或库存快照。连续时点直接相加可能重复计算同一批存量。";
        }
        return null;
    }

    static String count(String text) {
        var size = SIZE.matcher(text);
        String stated = "";
        while (size.find()) {
            stated = size.group(1);
        }
        return "列举的成员、数量或合计范围不一致，请核对成员名称和数量"
                + (stated.isEmpty() ? "" : "（原文为「" + stated + "」）")
                + "后再查询。";
    }

    public static @Nullable String calculation(String text) {
        if (text.length() > 512) {
            return null;
        }
        if (text.contains("单价") && text.matches(".*(?:乘|×|加权).*")) {
            return "请先确认数量和单价是否来自同一明细行，核对数量单位、币种和每份单价的计价基准，并选择已发布的两个指标。";
        }
        if (text.matches(".*(?:分摊|均摊|平摊).*") && text.matches(".*(?:不同|独立|去重|只算|只计).*")) {
            return "请确认分摊对象和已发布的去重计数口径，不能直接按记录数分摊。";
        }
        if (text.matches(".*(?:唯一|同一).*(?:在哪|属于|所在|对应|关联).*")) {
            return "请确认用于区分对象的完整标识及归属范围。同一个编号在不同范围内可能重复。";
        }
        return null;
    }
}

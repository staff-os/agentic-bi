package io.staffos.agent;

import io.staffos.agent.nlq.EditPeriod;
import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.SemanticQuery;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 识别用户明确要求修改的槽位。所有表达都要完整匹配，未识别的残余要求留给用户确认。 */
final class EditLanguage {
    private static final Vocabulary LEXICON = Vocabulary.of("edit");

    private static final String NUMBER = EditPeriod.NUMBER;
    private static final Pattern POSITION =
            Pattern.compile(
                    "^(只(?:保留|看|留))?第(" + NUMBER + ")(?:个|项|列)(?:指标)?(?:(?:替换成|换成|改为|改成)(.+))?$");
    private static final Pattern RESTORE =
            Pattern.compile(
                    "^(?:恢复到?|回到|回退到|还原到?|退回到?)第("
                            + NUMBER
                            + "|[1-9][0-9]{3})(?:轮|步|次)(?:当时)?(?:的)?(?:查询|结果|条件|口径)?[。？?]?$");
    private static final Pattern METRIC =
            Pattern.compile(
                    "^(?:改查|改看|改用|改成看|换成看|(?:只)?(?:把|将)?指标(?:改为|改成|换成|换为|切换到)|只改指标为|换个指标看)(.{1,40})$");
    private static final Pattern DROP =
            Pattern.compile("^(?:把|将)?(.{1,30}?)(?:这个|的)?(分组|筛选|限制|条件)(?:也)?(?:去掉|取消|删除|拿掉|移除)$");

    static final Pattern REPEAT =
            Pattern.compile(
                    "^(.{1,8}?月)也?(?:按|照|沿用)(?:这个|原来的?|之前的?)顺序(?:选|取|保留)("
                            + NUMBER
                            + ")(?:个|项|名|条)?$");
    static final Pattern EXTREME =
            Pattern.compile(
                    LEXICON.expand("^(?:{{change.filter}})(.{0,24}?)({{change.rank}})的?(")
                            + NUMBER
                            + ")(?:个|名|项)?(?:的)?(.{0,25})$");

    private EditLanguage() {}

    /** 这些片段依赖前态。失败后的增量指令不能作为新问题自动查数。 */
    static boolean continuation(String text) {
        return text.matches(
                        LEXICON.expand("^(?:{{clause.prefix}}|前[一二两三四五六七八九十0-9]|按|上次|刚才|第.+列).*"))
                || text.matches(".+呢[？?。]?")
                || text.matches(
                        "^(?:(?:今日|昨天|昨日|上周|本周|上个?月|本月|(?:[0-9]{4}年)?[0-9一二两三四五六七八九十]{1,3}月(?:[0-9一二两三四五六七八九十]{1,3}[日号])?)(?:[，,。？?].*)?|同比|环比)$");
    }

    static boolean operation(String text) {
        return text.matches(
                        LEXICON.expand(
                                "^(?:只留下?|只算|仅(?:看|显示)|{{members.apply}}|第.+项换成|把.+排除掉|只保留第).+"))
                || text.matches("反转排序|(?:顺序|排序)(?:反过来|倒过来|反转)")
                || DROP.matcher(text.split("[，,]", 2)[0]).matches()
                || EditRanking.looksLike(text)
                || POSITION.matcher(text).matches()
                || REPEAT.matcher(text).matches()
                || text.startsWith("按") && SpokenOrder.direction(text) != null;
    }

    static int restore(String text) {
        var m = RESTORE.matcher(text);
        return m.matches() ? number(m.group(1)) : 0;
    }

    static int number(String token) {
        return EditPeriod.number(token);
    }

    static boolean extended(String text) {
        String first = text.split("[，,；;]", 2)[0].strip();
        return RatioEdit.parse(first) != null
                || EditPeriod.command(first)
                        && (!first.matches(LEXICON.expand("^(?:那)?(?:{{change.period}})$"))
                                || !first.equals(text))
                || first.matches(
                        LEXICON.expand("^(?:{{change.time}})(?:往前|向前)?(?:{{change.replace}}).+"))
                || first.matches(
                        LEXICON.expand("^(?:{{members.add}}|把.+也加|把.+也算|{{change.group}}).+"))
                || first.matches(LEXICON.expand("^(?:{{change.verb}})(?!按|第).+"))
                || first.matches("^(?:顺序|排序)(?:倒过来|反转|反过来)$")
                || first.matches(LEXICON.expand("^(?:{{change.order}})(?:排序|排列|排|列出|展示)?$"));
    }

    static @Nullable Integer limit(String word) {
        return EditRanking.limit(word);
    }

    static String normalize(String word) {
        String direction = EditRanking.direction(word);
        if (direction != null) {
            return direction;
        }
        Integer top = limit(word);
        if (top != null) {
            return "只保留前" + top + "名";
        }
        word = EditIntent.normalize(word);
        if (word.matches("(?:顺序|排序)(?:反过来|倒过来|反转)")) {
            return "反转排序";
        }
        var drop = DROP.matcher(word);
        if (drop.matches()) {
            return ("分组".equals(drop.group(2)) ? "移除分组" : "移除限制") + drop.group(1);
        }
        return word.replaceFirst("^(?:如果)?(?:在这部分里|在此范围内|在这些结果中)", "")
                .replaceFirst("^(?:只留下|只留(?!下)|只算|限定为)", "只看")
                .replaceFirst(LEXICON.expand("^(?:{{members.combine}})"), "再加上")
                .replaceFirst("^(?:增加筛选|增加条件)", "新增条件")
                .replaceFirst("^(?:去掉其中|删除成员|移除其中|剔除)", "去掉")
                .replaceFirst("^(?:把|将)(.+?)(?:也)?(?:加进去|加进来|算上|算进去|一起算)$", "再加上$1")
                .replaceFirst("^(?:把|将)(.+?)(?:去掉|拿掉|删掉|删除|移除)$", "去掉$1")
                .replaceFirst("^(?:改按|换成按|分组改为|分组换成|改成按)", "改为按")
                .replaceFirst("^(?:加一层|新增分组|增加分组|再加一层)(?:按)?", "再按")
                .replaceFirst("^保持不变$", "其他条件不变")
                .replaceFirst("^(?:把|将)(.+?)排除掉?$", "排除$1")
                .replaceFirst("^变成按", "改为按")
                .replaceFirst("^(再?按.+?)(?:来列|细分一下|细分|分别列出)$", "$1分组")
                .replaceFirst("^如果把", "把");
    }

    record MetricEdit(int index, @Nullable String name) {}

    static @Nullable MetricEdit metric(String word) {
        var match = POSITION.matcher(word);
        if (match.matches() && (match.group(1) == null) != (match.group(3) == null)) {
            return new MetricEdit(number(match.group(2)) - 1, match.group(3));
        }
        var single = METRIC.matcher(word);
        return single.matches() ? new MetricEdit(-1, single.group(1)) : null;
    }

    private static boolean plainOrder(SemanticQuery q) {
        if (q.orderBy().isEmpty()) {
            return q.limit() == null;
        }
        return q.orderBy().size() == 1
                && q.metrics().size() == 1
                && q.orderBy().getFirst().field().equals(q.metrics().getFirst().metric());
    }

    /** 直接换指标不能删掉计算或门槛，只有原排序依据就是唯一指标时才允许替换排序依据。 */
    static boolean replaceable(SemanticQuery q) {
        var time = q.time();
        var filters = q.filters();
        return q.derived().isEmpty()
                && q.having() == null
                && plainOrder(q)
                && time != null
                && time.compare().isEmpty()
                && time.field() == null
                && !time.allRecords()
                && (filters == null
                        || filters.leaves().stream()
                                .allMatch(f ->
                                        List.of("eq", "in", "ne", "not_in", "is_null")
                                                .contains(f.op())))
                && q.metrics().stream()
                        .allMatch(m ->
                                m.projection() == null && m.caliber() == null && m.alias() == null);
    }
}

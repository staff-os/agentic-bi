package io.staffos.agent;

import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 识别用户明确要求修改的槽位。所有表达都要完整匹配，未识别的残余要求留给用户确认。 */
final class EditLanguage {
    private static final String NUMBER = "(?:[1-9][0-9]{0,2}|[一二两三四五六七八九十]|十一|十二)";
    private static final Pattern MONTH =
            Pattern.compile("^(?:([12][0-9]{3})年)?(" + NUMBER + ")月份?$");
    private static final Pattern POSITION =
            Pattern.compile(
                    "^(只(?:保留|看|留))?第(" + NUMBER + ")(?:个|项|列)(?:指标)?(?:(?:替换成|换成|改为|改成)(.+))?$");
    private static final Pattern RESTORE =
            Pattern.compile(
                    "^(?:恢复到|回到)第(" + NUMBER + "|[1-9][0-9]{3})轮(?:当时)?(?:的)?(?:查询|结果|条件)?[。？?]?$");
    private static final Pattern LIMIT =
            Pattern.compile("^(?:只保留|只取|保留|取|截到|截取|显示)前(" + NUMBER + ")(?:名|项|个|行|条)?(?:即可|就可以)?$");
    private static final Pattern METRIC =
            Pattern.compile("^(?:改查|改看|改用|改成看|换成看|指标改为|指标换成)(.{1,40})$");
    private static final Pattern DROP =
            Pattern.compile("^(?:把|将)?(.{1,30}?)(?:这个|的)?(分组|筛选|限制|条件)(?:也)?(?:去掉|取消|删除|拿掉|移除)$");

    static final Pattern REPEAT =
            Pattern.compile(
                    "^(.{1,8}?月)也?(?:按|照|沿用)(?:这个|原来的?|之前的?)顺序(?:选|取|保留)("
                            + NUMBER
                            + ")(?:个|项|名|条)?$");
    static final Pattern EXTREME =
            Pattern.compile(
                    "^(?:改看|只看|仅显示|仅看|只显示|只取)(.{0,24}?)(最高|最多|最低|最少|前|后)的?("
                            + NUMBER
                            + ")(?:个|名|项)?(?:的)?(.{0,25})$");

    private EditLanguage() {}

    static boolean operation(String text) {
        return text.matches(
                        "^(?:只留下?|只算|仅(?:看|显示)|限定为|再限定|还要包括|另外包括|改查|改看|改用|在这部分里|顺序倒过来|变成按|第.+项换成|把.+排除掉|只保留第).+")
                || text.matches("(?:顺序|排序)(?:反过来|倒过来|反转)")
                || DROP.matcher(text.split("[，,]", 2)[0]).matches()
                || LIMIT.matcher(text).matches()
                || POSITION.matcher(text).matches()
                || REPEAT.matcher(text).matches()
                || text.startsWith("按") && SpokenOrder.direction(text) != null;
    }

    static int restore(String text) {
        var m = RESTORE.matcher(text);
        return m.matches() ? number(m.group(1)) : 0;
    }

    static int number(String s) {
        if (Character.isDigit(s.charAt(0))) {
            return Integer.parseInt(s);
        }
        return switch (s) {
            case "两" -> 2;
            case "十" -> 10;
            case "十一" -> 11;
            case "十二" -> 12;
            default -> "零一二三四五六七八九".indexOf(s);
        };
    }

    static TimeSpec.@Nullable TimeRange month(String text, LocalDate today) {
        var m = MONTH.matcher(text);
        if (!m.matches()) {
            return null;
        }
        int n = number(m.group(2));
        if (n < 1 || n > 12) {
            return null;
        }
        var month =
                YearMonth.of(
                        m.group(1) == null ? today.getYear() : Integer.parseInt(m.group(1)), n);
        if (month.isAfter(YearMonth.from(today))) {
            return null;
        }
        return TimeSpec.TimeRange.absolute(month.atDay(1), month.atEndOfMonth());
    }

    static String normalize(String word) {
        if (word.matches("(?:顺序|排序)(?:反过来|倒过来|反转)")) {
            return "反转排序";
        }
        var drop = DROP.matcher(word);
        if (drop.matches()) {
            return ("分组".equals(drop.group(2)) ? "移除分组" : "移除限制") + drop.group(1);
        }
        var limit = LIMIT.matcher(word);
        if (limit.matches()) {
            return "只保留前" + number(limit.group(1)) + "名";
        }
        return word.replaceFirst("^(?:如果)?(?:在这部分里|在此范围内|在这些结果中)", "")
                .replaceFirst("^(?:只留下|只留(?!下)|只算|只保留(?!第|前)|限定为)", "只看")
                .replaceFirst("^(?:还要包括|另外包括|再包括)", "再加上")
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

    /** 只有单期的普通指标查询才允许就地换指标，不能借此删掉计算、排名或数值条件。 */
    static boolean replaceable(SemanticQuery q) {
        var time = q.time();
        var filters = q.filters();
        return q.derived().isEmpty()
                && q.having() == null
                && q.orderBy().isEmpty()
                && q.limit() == null
                && time != null
                && time.compare().isEmpty()
                && time.field() == null
                && !time.allRecords()
                && (filters == null
                        || filters.leaves().stream()
                                .allMatch(
                                        f -> List.of("eq", "in", "ne", "not_in").contains(f.op())))
                && q.metrics().stream()
                        .allMatch(m ->
                                m.projection() == null && m.caliber() == null && m.alias() == null);
    }
}

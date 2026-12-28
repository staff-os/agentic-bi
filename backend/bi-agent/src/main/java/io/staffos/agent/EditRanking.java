package io.staffos.agent;

import io.staffos.agent.nlq.EditPeriod;
import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.query.protocol.SemanticQuery;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 区分名次、取前若干个与解除截断。任意单个名次不能偷换为前若干名。 */
final class EditRanking {
    private static final String ASK =
            "(?:(?:请|再|先|那|就|给我)?(?:只|仅)?(?:想|需要)?(?:保留|留下|显示|留|选取|取|看|列出|列|给我|给|要|截到|截取|选|返回|展示|显示出)?(?:其中的?)?(?:排名)?)";
    private static final String END = "(?:结果|记录|数据)?(?:就行了?|即可|就好|就可以了?|够了|都要|都给我|全部显示|都列出来)?";
    private static final Pattern FIRST =
            Pattern.compile(
                    "^"
                            + ASK
                            + "(?:排在?第[一1](?:名|位|项|个|行|条)?的?|第[一1](?:名|位|项|个|行|条|家|种|组)|首位|榜首|最?前面?的?(?:那)?[一1](?:个|条|行|项|名|位|种|家|组))"
                            + END
                            + "$");
    private static final Pattern COUNT =
            Pattern.compile(
                    "^"
                            + ASK
                            + "(?:前面|前边|最前|头|前|(?i:top))的?\\s*("
                            + EditPeriod.NUMBER
                            + ")(?:名|项|个|行|条|种|家|组|位)?"
                            + END
                            + "$");
    private static final Pattern RANK =
            Pattern.compile(
                    "^"
                            + ASK
                            + "(?:第[0-9一二两三四五六七八九十几]+[名位行条]|前[0-9一二两三四五六七八九十几]+(?:名|位|项|行|个|条|组|家)|(?i:top)\\s*\\d+|头[0-9一二两三四五六七八九十几]+).*");
    private static final Pattern UNLIMITED =
            Pattern.compile(
                    "^(?:把|将)?(?:取消|删除|去掉|解除|不再|不要)?(?:前(几|"
                            + EditPeriod.NUMBER
                            + ")名|名次|排名|行数|数量|条数)(?:的)?限制(?:去掉|取消|解除|移除)?(?:[，,；;](.+))?$");

    private EditRanking() {}

    private static final Pattern FRONT =
            Pattern.compile(
                    "^(?:改为|改成|请|那就|排成)?(?:把|让)?(?:数值|金额|数量)?(?:较|更)?([高低多少大小])的?(?:排|放|列)?(?:在|到)?(?:最)?前(?:面|边|头)?(?:排|展示|显示)?$");
    private static final Pattern DIRECTION =
            Pattern.compile(
                    "^(?:改为|改成|请|按|换成|再)?(?:按)?(?:从|由)?([高低多少大小])(?:的)?(?:往|到|至|排到)([高低多少大小])(?:的)?(?:排|排一下|排列|列出|展示|排序|显示|给我|看)?$");

    static @Nullable String direction(String text) {
        var front = FRONT.matcher(text);
        if (front.matches()) {
            return "低少小".contains(front.group(1)) ? "升序" : "降序";
        }
        var way = DIRECTION.matcher(text);
        if (!way.matches()) {
            return null;
        }
        return switch (way.group(1) + way.group(2)) {
            case "低高", "少多", "小大" -> "升序";
            case "高低", "多少", "大小" -> "降序";
            default -> null;
        };
    }

    /** 仅保留一个结果本身没有给出排序依据，必须有上轮已确认的顺序。 */
    static boolean oneOfCurrent(String text) {
        return text.matches(
                "^(?:那|再|现在|请)?(?:只|仅|就)(?:给我|取|要|保留|留|看|选|留下|显示|展示|返回)(?:其中的?|最前面的?|排在前面的?)?[一1](?:项|个|行|条|组|家|种|位|名)(?:结果|记录|数据)?(?:就行了?|即可|就好)?$");
    }

    static boolean position(String term) {
        return looksLike(term)
                || term.matches(
                        "^(?:(?:最[高低多少大小好差长短快慢]|前|后|倒数|第)(?:的)?(?:"
                                + EditPeriod.NUMBER
                                + "|几)?(?:[个位条名项行家]|[。?？]|$)|首[位名条行]).*");
    }

    static @Nullable Integer limit(String text) {
        if (FIRST.matcher(text).matches()) {
            return 1;
        }
        var count = COUNT.matcher(text);
        return count.matches() ? EditPeriod.number(count.group(1)) : null;
    }

    static boolean looksLike(Object input) {
        if (!(input instanceof String text) || EditIntent.explanation(text)) {
            return false;
        }
        String word = EditIntent.first(text);
        return RANK.matcher(word).matches()
                || limit(word) != null
                || remove(text)
                || direction(word) != null
                || oneOfCurrent(word);
    }

    static boolean remove(String text) {
        return EditIntent.first(text).matches(".*(?:取消|删除|去掉|解除|不再|不要|移除).*")
                && UNLIMITED.matcher(text).matches();
    }

    static @Nullable List<SemanticQuery.OrderBy> fullOrder(
            String text, List<SemanticQuery.OrderBy> current, @Nullable Integer limit) {
        var request = UNLIMITED.matcher(text);
        if (!request.matches() || current.size() != 1 || limit == null) {
            return null;
        }
        String previous = request.group(1);
        if (previous != null && !previous.equals("几") && EditPeriod.number(previous) != limit) {
            return null;
        }
        String direction = request.group(2);
        if (direction == null
                || direction.matches("(?:仍然?|依然|继续|保持|沿用)?(?:按|照)?原(?:来|先|有)?的?(?:顺序|排序)(?:不变)?")) {
            return current;
        }
        String tail = direction.replaceFirst("^(?:仍然?|依然|继续|改为|改成)", "");
        Boolean ascending = SpokenOrder.direction(tail);
        if (ascending == null || !SpokenOrder.withoutDirection(tail).isEmpty()) {
            return null;
        }
        var prior = current.getFirst();
        if (direction.matches("^(?:仍|依然|继续).*") && prior.desc() == ascending) {
            return null;
        }
        return List.of(new SemanticQuery.OrderBy(prior.field(), !ascending));
    }

    static boolean durationOrder(String word) {
        return word.matches(".*(?:从|由)?(?:长[到往]短|短[到往]长)(?:排|排序|排列|排一下|列出|看)?$");
    }

    static @Nullable String duration(
            String word,
            List<SemanticQuery.MetricRef> metrics,
            List<SemanticQuery.Derived> derived,
            io.staffos.query.protocol.TimeSpec time,
            io.staffos.semantic.model.SemanticModel model,
            io.staffos.semantic.model.Dataset ds) {
        if (metrics.size() != 1 || !derived.isEmpty() || time.grain() != null) {
            return null;
        }
        var ref = metrics.getFirst();
        var metric = model.metric(ref.metric()).orElseThrow();
        String unit = metric.unit();
        var projection = ref.projection();
        if (projection != null) {
            if (!"average".equals(projection.operation())) {
                return null;
            }
            var raw = ds.field(projection.field()).orElseThrow();
            String name = java.util.Objects.toString(raw.description(), "");
            if (!name.matches(".*(?:分钟|秒|小时|天|日)(?:数|[）)])?$")) {
                return null;
            }
        } else if (!unit.matches("天|日|小时|分钟|秒|毫秒|ms|min|h|s")) {
            return null;
        }
        var normalized =
                word.replaceFirst("(?:从|由)?短[到往]长", "升序")
                        .replaceFirst("(?:从|由)?长[到往]短", "降序")
                        .replaceFirst("排一下$", "排序");
        return normalized;
    }
}

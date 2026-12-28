package io.staffos.agent.route;

import io.staffos.skill.Skill;
import io.staffos.skill.SkillRegistry;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Routes a message by the keyword lists of the {@code data-intent-router} meta skill. Only the
 * user's own words are looked at, never earlier answers.
 */
public final class IntentRouter {
    private static final Pattern PICKS =
            Pattern.compile(
                    "(?:上涨|下滑|下跌|暴跌|波动)了?[^，,。的]{0,5}[0-9.]+\\s*(?:[%％]|个?百分点)"
                            + "|(?:环比|同比)(?:上涨|下滑|下跌)了?的"
                            + "|连续\\s*[0-9一二两三四五六七八九十]+\\s*(?:个?月|个?季度|周|个?星期|天|日)");
    private static final Pattern WHY = Pattern.compile("为什么|为何|原因|归因|怎么回事|诊断|异常|分析");

    private static final Pattern SOCIAL =
            Pattern.compile(
                    "(?:你好|您好|嗨|哈喽|早上好|早安|下午好|晚上好|晚安|在吗|在不在|你是谁|你叫什么|谢谢你?|多谢|辛苦了|好的|明白了|知道了|再见|拜拜|hi|hello|hey|thanks|ok)[呀啊啦哦呢吗]*");
    private static final Pattern HELP =
            Pattern.compile(
                    "你(都)?(能|会|可以)(做|干|帮|提供)什么|你能帮我什么|有什么功能|怎么(用|使用|提问|问数|生成周报|生成报告)"
                            + "|如何(使用|提问|问数|生成周报|生成报告)|使用帮助|^帮助$|^help$|介绍一下你");
    private static final Pattern CATALOG =
            Pattern.compile(
                    "数据集|数据目录|数据源|什么可以查|有什么可看|哪些可用的?表|可以分析什么|能看什么|哪些数据(?!指标)|什么数据"
                        + "|有什么表|哪些表|可用的?数据|可以用的?数据|能查(些)?什么|可以查(些)?什么|推荐.{0,10}(指标|数据)|用什么指标|用哪些指标|从哪.{0,6}入手|相关指标|关联指标");
    private static final Pattern DEFINITION =
            Pattern.compile(
                    "口径|定义|含义|什么意思|代表什么|指的是什么|指什么|怎么算出来|怎么(计算|统计|算|得出|理解|来的)|如何(计算|统计|定义)|计算(方式|公式|方法)|单位(是什么|呢|是啥)?$|数据来源"
                        + "|来源是|来自哪|来源于|取自哪|属于哪个数据集|在哪个数据集|是什么(意思)?[呀呢啊]?$|是啥|^什么是|介绍(一下|下)|解释(一下|下)"
                        + "|(哪些|什么)(可用的?|可以用的?)?(指标|维度|字段|列)|指标列表|维度列表|支持.{0,6}(拆分|分组|维度)|能(否|不能).{0,8}(分组|拆分)"
                        + "|可(以)?按.{0,8}(分析|拆分|分组)(吗|么)$");

    /** 句尾「是什么」多在问口径，带时间、排名或原因时问的是数。 */
    private static final Pattern WHAT = Pattern.compile("是(?:什么|啥)[呀呢啊]?$");

    private static final Pattern FIGURE =
            Pattern.compile(
                    "上周|本周|这周|上个?月|本月|这个?月|当日|今天|昨天|昨日|前天|去年|今年|季度"
                            + "|近[0-9一二两三四五六七八九十]+|[0-9]+[年月日周天]"
                            + "|最[高低多少大小好差快慢](?:的|.{0,5}[个名大家])|[前后][0-9一二两三四五六七八九十]|排名|排行"
                            + "|(?:下滑|下降|下跌|暴跌|减少|降低|上涨|上升|增长|增加|波动|变化|异常).{0,3}原因$");

    /** 问指标说明的名词，带时间也不是在取数。 */
    private static final Pattern ABOUT =
            Pattern.compile("(?:范围|逻辑|规则|标准|依据|意义|作用|用途|名称|全称|维度|字段|更新时间|更新频率)$");

    private static final Pattern MEASURE_LIMIT =
            Pattern.compile(
                    "(?:总额|总量|汇总|合计|总计|求和|均值|平均值|金额|数量)?.{0,4}(?:高于|超过|低于|至少|不少于|不低于|不超过|大于|小于|>=|<=|>|<)[0-9]+(?:\\.[0-9]+)?(?:[万千亿百]|百万)?(?:[\\p{IsHan}]|[%％])");

    /** 带明确期间、取数动作和数值范围的请求可能还会说明展示单位或指标口径。 */
    private static boolean explicitValues(String text) {
        if (NO_QUERY.matcher(text).find()
                || text.matches(".*(?:如何|怎么|含义|定义|解释|介绍|支持哪些|单位是什么|口径是什么|什么是).*")) {
            return false;
        }
        return (FIGURE.matcher(text).find() || text.matches(".*[一二三四五六七八九十]{1,3}月.*"))
                && text.matches(".*(?:列出|显示|给出|返回|展示|查出|找出|筛选出|分别列|多少).*")
                && (MEASURE_LIMIT.matcher(text).find()
                        || text.matches(".*(?:各|每个|按|实际).{1,36}(?:数值|金额|数量|总额|合计|总量|单位[为是]?).*"));
    }

    private static final Pattern DATA =
            Pattern.compile(
                    "上周|本周|这周|上个?月|本月|当日|今天|昨天|昨日|去年|今年|季度|近[0-9一二三四五六七八九十]+|[0-9]+[年月日周天]"
                        + "|[一二三四五六七八九十]{1,3}月份?.{1,48}(?:几[一-龥]|比重|百分比|按.{1,20}去重|去重计数|加权求和|逐行计算)|多少|几单|合计|总计|平均|趋势|同比|环比|增长|排名|排行|前[0-9一二三四五六七八九十]|占比|对比|拆开|按.{1,10}(看|拆|分)"
                        + "|^(?:顺序|排序)(?:反过来|倒过来|反转)[。？?]?$|不看|按变化[量率]|分别怎样|分别如何|查询|换成|去掉|不含|不包括|排除|剔除|不按|前者|后者|分别是|总额|统计一下|超过|低于|高于|只[看要]|明细|逐[条笔]|连续|^那.+呢|取消|前[几多少]|日均|售价|收入|销量|卖了|卖得");
    private static final Pattern SPLIT =
            Pattern.compile("[，,。；;？?]+\\s*|(?:然后|并且|同时|顺便|再帮我|并|再)(?=看|查|统计|分析|解释|说|给|帮|展示|告诉)");
    private static final Pattern NO_QUERY =
            Pattern.compile(
                    "(不要|不用|不需要|(?<!性|类|级|分|区|差)别|不想|先不|无需)(再|帮我)?(查|看|算|取数|分析|执行|统计)|只(想|要)?(解释|介绍|了解|看口径)");

    private final List<String> analysis;
    private final List<String> report;

    public IntentRouter(SkillRegistry skills) {
        Skill router =
                skills.skill("data-intent-router")
                        .orElseThrow(() ->
                                new IllegalStateException("data-intent-router skill is missing"));
        this.analysis = words(router.variables().get("analysis_keywords"));
        this.report = words(router.variables().get("report_keywords"));
    }

    private static List<String> words(Object value) {
        if (value instanceof List<?> l) {
            return l.stream().map(o -> String.valueOf(o).toLowerCase(Locale.ROOT)).toList();
        }
        return List.of();
    }

    /** 「环比上涨超过10%的省份」是在筛选分组，不是在问原因。 */
    private static boolean picksByChange(String m) {
        return PICKS.matcher(m).find() && !WHY.matcher(m).find();
    }

    public static boolean dataCue(String text) {
        return DATA.matcher(text).find();
    }

    boolean forbidsQuery(String text) {
        return NO_QUERY.matcher(text.replaceAll("[\\s，,。！？!?~～]+", "")).find();
    }

    /** 仅拆分明确的口径说明和取数请求，保留原始筛选、时间和排序条件。 */
    public record Parts(String metadata, String query) {}

    private static boolean asksForValues(String clause) {
        return dataCue(clause)
                && clause.matches(
                        "(?s).*(查|看|给|列出|展示|统计|多少|趋势|走势|同比|环比|增长|排名|排行|分组|占比|对比|拆开|合计|总计|均值|平均|几单).*");
    }

    public Optional<Parts> mixed(String message) {
        if (NO_QUERY.matcher(message).find() || !DEFINITION.matcher(message).find()) {
            return Optional.empty();
        }
        if (explicitValues(message)
                && message.matches(".*(?:沿用|按|使用|采用|保留)(?:原有|原|现行|默认|之前的)口径.*")) {
            return Optional.empty();
        }
        var split = SPLIT.matcher(message);
        while (split.find()) {
            String left = message.substring(0, split.start()).strip();
            String right = message.substring(split.end()).strip();
            if (route(left) == Intent.METADATA
                    && asksForValues(right)
                    && route(right) == Intent.QUERY) {
                return Optional.of(new Parts(left, right));
            }
            if (route(right) == Intent.METADATA
                    && asksForValues(left)
                    && route(left) == Intent.QUERY) {
                return Optional.of(new Parts(right, left));
            }
        }
        return Optional.empty();
    }

    private static boolean asksForFigure(String m) {
        var what = WHAT.matcher(m);
        if (!what.find()) {
            return false;
        }
        String about = m.substring(0, what.start());
        return FIGURE.matcher(about).find()
                && !DEFINITION.matcher(about).find()
                && !ABOUT.matcher(about).find();
    }

    public Intent route(String message) {
        String m = message.toLowerCase(Locale.ROOT).replaceAll("[\\s，,。！？!?~～]+", "");
        if (SOCIAL.matcher(m).matches() || m.matches("(你好|您好|嗨|哈喽)(你是谁|你叫什么|在吗|你好吗|智析助手|助手)")) {
            return Intent.CHAT;
        }
        if (HELP.matcher(m).find()) {
            return Intent.HELP;
        }
        if (m.matches(".*(天气|讲个笑话|写首诗|聊聊天|陪我聊|你好吗|星期几|几点了|你多大|吃饭了吗|过得怎么样|最近好吗).*")) {
            return Intent.CHAT;
        }
        if (DEFINITION.matcher(m).find() && explicitValues(m)) {
            return dataRoute(message);
        }
        if (m.matches(".*(推荐|相关|关联|用什么|用哪些|看哪些).*(指标|数据集|数据源).*")) {
            return Intent.DISCOVERY;
        }
        if (m.matches("(有哪些|有什么|能看哪些|可用的?)?(指标|维度|字段)(有哪些|都有什么|呢)?")
                || DEFINITION.matcher(m).find()
                        && !asksForFigure(m)
                        && !m.matches(".*(推荐|相关指标|关联指标|有哪些数据集).*")) {
            return Intent.METADATA;
        }
        if (CATALOG.matcher(m).find() && !m.matches(".*(查询|统计|查看|上周|本月|昨天).*(多少|趋势|排名).*")) {
            return Intent.DISCOVERY;
        }
        if (NO_QUERY.matcher(m).find()) {
            return Intent.UNKNOWN;
        }
        if (m.matches("(帮我|请|麻烦)?(看看|看一下|分析一下|试试|随便看看|怎么说)")) {
            return Intent.UNKNOWN;
        }
        return dataRoute(message);
    }

    public Intent dataRoute(String message) {
        String m = message.toLowerCase(Locale.ROOT);
        // 「上月报废数量」里没有月报，「报告厅」是场地。
        String reports =
                m.replaceAll("[日周月]报(?=[废修名工价警销错税关损刊纸社摊])", "").replaceAll("报告[厅会员人单]", "");
        if (report.stream().anyMatch(reports::contains)) {
            return Intent.REPORT;
        }
        // 「退款原因数」是在数有几种，不是在问原因。
        // 「各停机原因的时长」是按原因分组。
        String asked =
                m.replaceAll("原因个?数", "")
                        .replaceAll("(?:各|按|每个|每种|每类|不同)(?:个|种|类)?[^，,。？?的]{0,8}原因", "");
        if (analysis.stream().anyMatch(asked::contains) && !picksByChange(m)) {
            return Intent.ANALYSIS;
        }
        return Intent.QUERY;
    }
}

package io.staffos.agent.route;

import io.staffos.language.Vocabulary;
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
    private static final Vocabulary LEXICON = Vocabulary.of("routing");

    private static final Pattern PICKS =
            Pattern.compile(
                    "(?:上涨|下滑|下跌|暴跌|波动)了?[^，,。的]{0,5}[0-9.]+\\s*(?:[%％]|个?百分点)"
                            + "|(?:环比|同比)(?:上涨|下滑|下跌)了?的"
                            + "|连续\\s*[0-9一二两三四五六七八九十]+\\s*(?:个?月|个?季度|周|个?星期|天|日)");
    private static final Pattern WHY = Pattern.compile(LEXICON.alternatives("intent.reason"));

    private static final Pattern SOCIAL =
            Pattern.compile(
                    LEXICON.expand("(?:{{intent.greeting}}|谢谢你?|{{intent.response}})[呀啊啦哦呢吗]*"));
    private static final Pattern HELP =
            Pattern.compile(
                    LEXICON.expand(
                            "你(都)?(能|会|可以)(做|干|帮|提供)什么|你能帮我什么|有什么功能|怎么({{intent.help}})|如何(使用|提问|问数|生成周报|生成报告)|使用帮助|^帮助$|^help$|介绍一下你"));

    private static Pattern forms(String... parts) {
        return Pattern.compile(LEXICON.expand(String.join("|", parts)));
    }

    private static final Pattern CATALOG =
            forms(
                    "{{catalog.scope}}",
                    "哪些可用的?表|哪些数据(?!指标)",
                    "(?:可用|可以用)的?数据|(?:能|可以)查些?什么",
                    "推荐.{0,10}(?:指标|数据)|从哪.{0,6}入手|{{catalog.suggestion}}");

    private static final Pattern DEFINITION =
            forms(
                    "{{intent.definition}}|{{intent.provenance}}",
                    "怎么(?:{{intent.calculation}})|如何(?:计算|统计|定义)|计算(?:{{definition.method}})",
                    "单位(?:是什么|呢|是啥)?$|是什么(?:意思)?[呀呢啊]?$|是啥|^什么是",
                    "(?:介绍|解释)(?:一下|下)",
                    "(?:哪些|什么)(?:可用的?|可以用的?)?(?:{{definition.object}})|{{definition.list}}",
                    "支持.{0,6}(?:拆分|分组|维度)|能(?:否|不能).{0,8}(?:分组|拆分)",
                    "可以?按.{0,8}(?:分析|拆分|分组)(?:吗|么)$");

    /** 句尾「是什么」多在问口径，带时间、排名或原因时问的是数。 */
    private static final Pattern WHAT = Pattern.compile("是(?:什么|啥)[呀呢啊]?$");

    private static final String NUMBER = "[0-9一二三四五六七八九十]";
    private static final String WINDOW = "上周|本周|这周|上个?月|近" + NUMBER + "+|[0-9]+[年月日周天]";
    private static final Pattern FIGURE =
            forms(
                    WINDOW,
                    "本月|这个?月|{{intent.relative}}",
                    "最[高低多少大小好差快慢](?:的|.{0,5}[个名大家])|[前后]" + NUMBER + "|排名|排行",
                    "(?:{{intent.change}}).{0,3}原因$");

    /** 问指标说明的名词，带时间也不是在取数。 */
    private static final Pattern ABOUT =
            Pattern.compile(LEXICON.expand("(?:{{intent.attribute}})$"));

    private static final Pattern MEASURE_LIMIT =
            Pattern.compile(
                    LEXICON.expand(
                            "(?:{{intent.total}})?.{0,4}(?:{{intent.comparator}}|>=|<=|>|<)[0-9]+(?:\\.[0-9]+)?(?:[万千亿百]|百万)?(?:[\\p{IsHan}]|[%％])"));

    /** 带明确期间、取数动作和数值范围的请求可能还会说明展示单位或指标口径。 */
    private static boolean explicitValues(String text) {
        if (NO_QUERY.matcher(text).find()
                || text.matches(LEXICON.expand(".*(?:{{intent.explanation}}).*"))) {
            return false;
        }
        return (FIGURE.matcher(text).find() || text.matches(".*[一二三四五六七八九十]{1,3}月.*"))
                && text.matches(LEXICON.expand(".*(?:{{intent.request}}).*"))
                && (MEASURE_LIMIT.matcher(text).find()
                        || text.matches(
                                LEXICON.expand(
                                        ".*(?:各|每个|按|实际).{1,36}(?:{{intent.measure}}|单位[为是]?).*")));
    }

    private static final Pattern DATA =
            forms(
                    WINDOW,
                    "{{intent.period}}|{{intent.aggregate}}|{{query.quantity}}",
                    "[一二三四五六七八九十]{1,3}月份?.{1,48}(?:几[一-龥]|比重|百分比|按.{1,20}去重|去重计数|加权求和|逐行计算)",
                    "前" + NUMBER + "|前[几多少]|按.{1,10}(看|拆|分)|按变化[量率]",
                    "^(?:顺序|排序)(?:反过来|倒过来|反转)[。？?]?$",
                    "{{query.action}}|{{intent.edit}}|只[看要]|逐[条笔]|^那.+呢");
    private static final Pattern SPLIT =
            Pattern.compile(
                    LEXICON.expand("[，,。；;？?]+\\s*|(?:{{intent.next}})(?=看|{{intent.verb}})"));
    private static final Pattern NO_QUERY =
            Pattern.compile(
                    LEXICON.expand(
                            "(不要|不用|不需要|(?<!性|类|级|分|区|差)别|不想|先不|无需)(再|帮我)?({{intent.execute}})|只(想|要)?(解释|介绍|了解|看口径)"));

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
        return dataCue(clause) && clause.matches(LEXICON.expand("(?s).*({{intent.value}}).*"));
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
        if (SOCIAL.matcher(m).matches()
                || m.matches(LEXICON.expand("(你好|您好|嗨|哈喽)({{intent.identity}})"))) {
            return Intent.CHAT;
        }
        if (HELP.matcher(m).find()) {
            return Intent.HELP;
        }
        if (m.matches(LEXICON.expand(".*({{intent.social}}).*"))) {
            return Intent.CHAT;
        }
        if (DEFINITION.matcher(m).find() && explicitValues(m)) {
            return dataRoute(message);
        }
        if (m.matches(LEXICON.expand(".*({{intent.related}}).*(指标|数据集|数据源).*"))) {
            return Intent.DISCOVERY;
        }
        if (m.matches("(有哪些|有什么|能看哪些|可用的?)?(指标|维度|字段)(有哪些|都有什么|呢)?")
                || DEFINITION.matcher(m).find()
                        && !asksForFigure(m)
                        && !m.matches(".*(推荐|相关指标|关联指标|有哪些数据集).*")) {
            return Intent.METADATA;
        }
        if (CATALOG.matcher(m).find()
                && !m.matches(LEXICON.expand(".*({{intent.search}}).*(多少|趋势|排名).*"))) {
            return Intent.DISCOVERY;
        }
        if (NO_QUERY.matcher(m).find()) {
            return Intent.UNKNOWN;
        }
        if (m.matches(LEXICON.expand("(帮我|请|麻烦)?({{intent.trial}})"))) {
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
                        .replaceAll(
                                LEXICON.expand("(?:{{intent.split}})(?:个|种|类)?[^，,。？?的]{0,8}原因"),
                                "");
        if (analysis.stream().anyMatch(asked::contains) && !picksByChange(m)) {
            return Intent.ANALYSIS;
        }
        return Intent.QUERY;
    }
}

package io.staffos.agent.route;

import io.staffos.agent.nlq.QuestionParser.CatalogCue;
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
                    LEXICON.expand(
                            "(?:{{intent.picks_trend}})了?[^，,。的]{0,5}[0-9.]+\\s*(?:[%％]|个?百分点)"
                                    + "|(?:{{intent.picks_compare}})了?的"
                                    + "|连续\\s*[0-9一二两三四五六七八九十]+\\s*(?:个?月|个?季度|周|个?星期|天|日)"));
    private static final Pattern WHY = Pattern.compile(LEXICON.alternatives("intent.reason"));

    private static final Pattern SOCIAL =
            Pattern.compile(LEXICON.expand("(?:{{intent.greeting}}|{{intent.response}})[呀啊啦哦呢吗]*"));
    private static final Pattern HELP =
            Pattern.compile(
                    LEXICON.expand(
                            "你(都)?(能|会|可以)(做|干|帮|提供)什么|{{intent.help_phrase}}|怎么({{intent.help}})|如何({{intent.help_how}})|^帮助$|^help$"));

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
                    "怎么(?:{{intent.calculation}})|如何(?:{{intent.definition_how}})|计算(?:{{definition.method}})",
                    "单位(?:是什么|呢|是啥)?$|是什么(?:意思)?[呀呢啊]?$|是啥|^什么是",
                    "(?:{{intent.definition_intro}})",
                    "(?:哪些|什么)(?:可用的?|可以用的?)?(?:{{definition.object}})(?!出)|{{definition.list}}",
                    "支持.{0,6}(?:{{intent.group_noun}})|能(?:否|不能).{0,8}(?:{{intent.group_noun}})",
                    "可以?按.{0,8}(?:{{intent.group_verb}})(?:吗|么)$");

    /** 句尾或列举子句前的「是什么」多在问具体结果，带时间、排名或原因时问的是数。 */
    private static final Pattern WHAT =
            Pattern.compile("是(?:什么|啥)[呀呢啊]?(?:$|(?=(?:列出|给出|显示|返回|展示)))");

    private static final String NUMBER = "[0-9一二三四五六七八九十]";
    private static final String WINDOW = "上周|本周|这周|上个?月|近" + NUMBER + "+|[0-9]+[年月日周天]";
    private static final Pattern FIGURE =
            forms(
                    WINDOW,
                    "本月|这个?月|{{intent.relative}}",
                    "最[高低多少大小好差快慢](?:的|.{0,5}[个名大家])|[前后]" + NUMBER + "|{{intent.figure_rank}}",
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
                    "^(?:{{intent.order_reverse}})[。？?]?$",
                    "{{query.action}}|{{intent.edit}}|只[看要]|逐[条笔]|^那.+呢");
    private static final Pattern SPLIT =
            Pattern.compile(
                    LEXICON.expand("[，,。；;？?]+\\s*|(?:{{intent.next}})(?=看|{{intent.verb}})"));
    private static final Pattern NO_QUERY =
            Pattern.compile(
                    LEXICON.expand(
                            "({{intent.forbid_prefix}}|(?<!性|类|级|分|区|差)别)(再|帮我)?({{intent.execute}})|只(想|要)?({{intent.only_explain}})"));
    private static final Pattern KEEP_CALIBER =
            Pattern.compile(LEXICON.expand(".*(?:{{intent.keep_caliber}}).*"));
    private static final Pattern GROUPING_CLAUSE =
            Pattern.compile(LEXICON.expand("按照?[^，,。！？?\\s]{1,16}?(?:{{intent.group_clause}})"));
    private static final Pattern ASKS_ABOUT =
            Pattern.compile(
                    LEXICON.expand(
                            "(?!.*(?:{{followup.pronoun}}))\\s*[^，,。？?\\s]{2,12}呢\\s*[？?]?\\s*"));
    private static final Pattern DAY_KIND =
            Pattern.compile(LEXICON.alternatives("followup.day_kind"));
    private static final Pattern META_PRONOUN =
            Pattern.compile(LEXICON.expand(".*({{metadata.pronoun}}).*"));
    private static final Pattern META_FOLLOWUP =
            Pattern.compile(
                    LEXICON.expand(
                            "(那|还有|还|都)?(能|可以|支持|可)?(按|从)?(哪些|什么|有哪些|有什么)?({{metadata.term}})({{metadata.question}})?[的吗呢？?。"
                                + " ]*"));
    private static final Pattern META_DIMS =
            Pattern.compile(LEXICON.expand(".*({{intent.group_noun}}|按.+分析).*"));
    private static final Pattern META_LIST =
            Pattern.compile(
                    LEXICON.expand(
                            ".*({{metadata.list_prefix}}).*({{definition.object}}).*|.*({{definition.object}})({{metadata.list_suffix}})?[？?]?"));
    private static final Pattern DISCOVERY_LIST_ONLY =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:{{discovery.prefix}})?(?:我|现在|目前|当前)?(?:能|可以)?(?:查|看)?(?:有哪些|有什么|哪些|什么)?(?:可用的?|可以用的?)?(?:{{catalog.scope}}|数据|表)(?:有哪些|吗|呢)?[？?。！!\\s]*$"));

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
        return DATA.matcher(text).find() || io.staffos.agent.nlq.MultilingualQueries.route(text);
    }

    public boolean forbidsQuery(String text) {
        return NO_QUERY.matcher(text.replaceAll("[\\s，,。！？!?~～]+", "")).find();
    }

    /** 去掉分组子句后的文本；用于避免分组名本身触发闲聊误判。 */
    public Optional<String> withoutGroupingClause(String text) {
        String replaced = GROUPING_CLAUSE.matcher(text).replaceFirst("按字段分组");
        return replaced.equals(text) ? Optional.empty() : Optional.of(replaced);
    }

    /** 已有上文查询时，识别简短追问或工作日/节假日限定。 */
    public boolean isFollowUpCue(String text) {
        return ASKS_ABOUT.matcher(text).matches() || DAY_KIND.matcher(text).find();
    }

    /** 未配置目录模型时的目录发现兜底：区分纯列表问句与按主题/焦点推荐。 */
    public static CatalogCue fallbackDiscoveryCue(String text) {
        boolean reference = META_PRONOUN.matcher(text).matches();
        if (!reference && DISCOVERY_LIST_ONLY.matcher(text.strip()).matches()) {
            return new CatalogCue(CatalogCue.Action.LIST_ALL, "", false);
        }
        return new CatalogCue(CatalogCue.Action.RECOMMEND, text, reference);
    }

    /** 未配置目录模型时的元数据意图兜底：区分维度询问、目录列表和需有指代证据的焦点复用。 */
    public static CatalogCue fallbackMetadataCue(String text) {
        boolean dims = META_DIMS.matcher(text).matches();
        boolean listing = META_LIST.matcher(text).matches();
        boolean reference =
                META_PRONOUN.matcher(text).matches()
                        || META_FOLLOWUP.matcher(text.strip()).matches();
        CatalogCue.Action action =
                dims
                        ? CatalogCue.Action.DIMENSIONS
                        : listing ? CatalogCue.Action.LIST_ALL : CatalogCue.Action.DEFINITION;
        return new CatalogCue(action, "", reference);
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
        if (explicitValues(message) && KEEP_CALIBER.matcher(message).matches()) {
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
                || m.matches(LEXICON.expand("({{intent.hello}})({{intent.identity}})"))) {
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
        if (m.matches(LEXICON.expand(".*({{intent.related}}).*({{intent.catalog_target}}).*"))) {
            return Intent.DISCOVERY;
        }
        if (m.matches(LEXICON.expand("(有哪些|有什么|能看哪些|可用的?)?({{definition.object}})(有哪些|都有什么|呢)?"))
                || DEFINITION.matcher(m).find()
                        && !asksForFigure(m)
                        && !m.matches(LEXICON.expand(".*({{intent.definition_exclude}}).*"))) {
            return Intent.METADATA;
        }
        if (CATALOG.matcher(m).find()
                && !m.matches(
                        LEXICON.expand(".*({{intent.search}}).*({{intent.search_value}}).*"))) {
            return Intent.DISCOVERY;
        }
        if (NO_QUERY.matcher(m).find()) {
            return Intent.UNKNOWN;
        }
        if (m.matches(LEXICON.expand("({{intent.polite_prefix}})?({{intent.trial}})"))) {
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

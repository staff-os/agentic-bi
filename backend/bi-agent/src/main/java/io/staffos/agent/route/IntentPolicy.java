package io.staffos.agent.route;

import io.staffos.agent.nlq.NluPredictor.Language;
import java.text.Normalizer;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 第二阶段的执行边界。分类器永远不能授予取数、分析或报告权限。 */
public final class IntentPolicy {
    private IntentPolicy() {}

    public record Reply(Intent intent, boolean english) {
        public Reply {
            if (intent == Intent.QUERY || intent == Intent.ANALYSIS || intent == Intent.REPORT) {
                throw new IllegalArgumentException("意图试点仅支持对话");
            }
        }
    }

    private static final Pattern DENY =
            Pattern.compile(
                    "(?<![a-z])(?:do not|don['’]?t|never|must not|should not|without|no"
                            + " (?:data|sql|queries|query|numbers|execution|fetch)|definition"
                            + " only|explanation only)(?![a-z])"
                            + "|(?:仅|只)(?:需|要|想|限|作)?(?:解释|说明|定义|介绍|讲解|了解|描述|回答问题|咨询)");
    // 按分句识别禁令，不穷举后续动词。否定修饰排序、筛选等操作时仍需原引擎核实条件。
    private static final Pattern RESTRICTED_COMMAND =
            Pattern.compile(
                    "(?:^|[,。;:!?、]) *(?:请|麻烦|也|再|先|暂时|千万|这次|我|你|还是|就|现在|希望|务必|都| ){0,6}"
                            + "(?:别|请勿|勿|禁止|不可|暂不|不要|无需|不必|不需要|不准|不能|不许|不得|不允许|不用|不想|先不)"
                            + "(?!排除|过滤|剔除|去掉|忽略|包含|按|限制|限定|显示前|保留|只|前|后|排序|分组|为空|大于|小于|低于|高于|超过)");
    private static final Pattern ENGLISH_CUE =
            Pattern.compile(
                    "(?<![a-z])(?:what|which|how|why|where|when|can|could|would|please|explain|define|meaning|help|show|find|list|available|hello|thanks|tell|give|describe|definition|metrics?|datasets?|calculate|compare|fetch|look"
                        + " up|generate|report|run|pull|query|analysis|by|last|previous)(?![a-z])");
    private static final Pattern DEFINITION =
            Pattern.compile(
                    "(?<![a-z])(?:define|definition|meaning|formula|explain|means?|stand"
                            + " for|calculated|computed|unit)(?![a-z])|^(?:what is|what's|what’s)"
                            + " |口径|定义|解释|含义|怎么算");
    private static final Pattern HELP =
            Pattern.compile(
                    "(?<![a-z])(?:help|tutorial|how (?:do|can|should) i|how to|what can you"
                            + " do)(?![a-z])|帮助|怎么用|如何使用");
    private static final Pattern CATALOG =
            Pattern.compile(
                    "(?:available|which|what|list|show|find|有哪些|能看).{0,48}(?:metrics?|datasets?|data"
                        + " sets?|dimensions?|indicators?|指标|维度|数据集)|(?:datasets?|metrics?|指标|数据集).{0,24}(?:available|有哪些)");
    private static final Pattern COMBINED =
            Pattern.compile(
                    "(?:and"
                        + " then|then|and|also|再|并|然后|同时|[,;，。]).{0,12}(?:(?<![a-z])(?:show|fetch|run|pull|give|calculate|query|report|list)(?![a-z])|查|展示|看|统计|计算|生成|分析)");

    static Language language(String text) {
        boolean latin =
                text.codePoints()
                        .anyMatch(c ->
                                Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN);
        boolean han =
                text.codePoints()
                        .anyMatch(
                                c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
        return han ? latin ? Language.MIXED : Language.ZH : latin ? Language.EN : Language.UNKNOWN;
    }

    static @Nullable Reply decide(
            String text,
            Language language,
            IntentRouter router,
            Supplier<Intent> prediction,
            BooleanSupplier verified,
            boolean choice) {
        String input =
                Normalizer.normalize(text, Normalizer.Form.NFKC)
                        .strip()
                        .toLowerCase(Locale.ROOT)
                        .replaceAll("(?U)\\s+", " ");
        boolean english =
                language == Language.EN
                        || language == Language.MIXED
                                && input.matches("^[a-z].*")
                                && ENGLISH_CUE.matcher(input).find();
        boolean denied =
                DENY.matcher(input).find()
                        || router.forbidsQuery(input)
                        || RESTRICTED_COMMAND.matcher(input).find();
        if (denied) {
            return new Reply(
                    DEFINITION.matcher(input).find() ? Intent.METADATA : Intent.UNKNOWN, english);
        }
        if (choice || verified.getAsBoolean()) {
            return null;
        }
        boolean foreign = language == Language.EN || ENGLISH_CUE.matcher(input).find();
        if (keepOriginal(text, router, foreign, language)) {
            return null;
        }
        if (foreign && COMBINED.matcher(input).find()) {
            return new Reply(Intent.UNKNOWN, english);
        }
        return nonQuery(prediction.get(), english, foreign, input);
    }

    private static boolean keepOriginal(
            String text, IntentRouter router, boolean foreign, Language language) {
        // 中文混合请求保留口径卡片和取数片段，单独的指标缩写仍交给原目录解析。
        if (router.mixed(text).isPresent()) {
            return true;
        }
        if (foreign) {
            return language == Language.EN
                    && text.strip().matches("[A-Z0-9_]{2,32}")
                    && !ENGLISH_CUE.matcher(text.toLowerCase(Locale.ROOT)).find();
        }
        Intent original = router.route(text);
        return original != Intent.QUERY && original != Intent.UNKNOWN || IntentRouter.dataCue(text);
    }

    private static @Nullable Reply nonQuery(
            Intent candidate, boolean english, boolean foreign, String input) {
        if (candidate == Intent.HELP
                || candidate == Intent.CHAT
                || candidate == Intent.METADATA
                || candidate == Intent.DISCOVERY) {
            return new Reply(candidate, english);
        }
        // 分类器拒判或失效时，明确的咨询仍不能落回查数。英文新动作尚未接通。
        if (foreign
                || HELP.matcher(input).find()
                || CATALOG.matcher(input).find()
                || DEFINITION.matcher(input).find()) {
            return new Reply(Intent.UNKNOWN, english);
        }
        return null;
    }
}

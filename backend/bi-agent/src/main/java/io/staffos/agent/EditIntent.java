package io.staffos.agent;

import io.staffos.agent.nlq.EditPeriod;
import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.regex.Pattern;

/** 先识别需要基线的指令，再决定能否执行。未支持的动作不能被闲聊吞掉。 */
final class EditIntent {
    private static final Vocabulary LEXICON = Vocabulary.of("edit");

    private static final Pattern NEW_TASK =
            Pattern.compile(
                    "^(?:现在|接下来|请)?(?:下(?:一)?个问题|换个问题|另(?:一)?个问题|重新提?问|新问题|重新开始)[：:，,]\\s*(.+)$");

    static String question(String text) {
        var matched = NEW_TASK.matcher(text.strip());
        return matched.matches() ? matched.group(1) : text;
    }

    private static final Pattern DOMAIN_ACTION =
            Pattern.compile(
                    "换算|折算|单位(?:改|换|变|调整|统一)|(?:改用|换用|按|以).{1,16}单位|去重|关联(?:到|上|表|查询|数据)?|联表|连接到");
    private static final Pattern COMMAND =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:(?:{{command.prefix}}).*)?(?:{{command.compute}}|单位(?:改|换|变|调整|统一)).*$"));
    private static final Pattern DISPLAY =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:{{rank.operation}}|前[0-9一二三四五六七八九十]|{{group.command}}|前面[0-9一二两三四五六七八九十]).*"));
    private static final Pattern GROUP =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:{{group.replace}})?按照?.{1,32}(?:{{group.action}})(?:一下|看看|展示|出来|统计)?$"));
    private static final Pattern VIEW =
            Pattern.compile(LEXICON.expand("^(?:{{measure.switch}})(?:一下)?(.{1,40})$"));
    private static final Pattern FILTER =
            Pattern.compile(
                    LEXICON.expand("^(?:{{filter.command}})(?:[\\p{IsHan}a-zA-Z0-9]{1,36})$"));
    private static final Pattern OVERWRITE =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:把|将)?(?:刚才的?|之前的?|上次的?|原有的?|原来?的?)?(?:筛选|筛选条件|过滤条件|限定范围)(?:直接)?(?:{{command.replace}})(.+)$"));

    private EditIntent() {}

    static String first(String text) {
        return text.strip().replaceFirst("呢?[?？。]?$", "").split("[，,；;]", 2)[0].strip();
    }

    static boolean explanation(String text) {
        return text.matches(
                        LEXICON.expand(
                                ".*(?:怎么(?:{{expression.action}})|{{help.question}}|可以.{0,16}吗|说明一下|解释|含义|介绍).*"))
                && !text.matches(LEXICON.expand(".*(?:{{command.output}}).*"));
    }

    static boolean unsupported(String text) {
        return DOMAIN_ACTION.matcher(text).find()
                && !explanation(text)
                && (COMMAND.matcher(text).matches()
                        || text.matches(
                                LEXICON.expand("^(?:{{scope.subject}}).*(?:单位|换算|折算|去重|关联).*"))
                        || text.matches(LEXICON.expand("^(?:{{scope.verb}}).*(?:单位|分组|统计).*")));
    }

    static boolean command(String text) {
        String first = first(text);
        if (explanation(text)) {
            return false;
        }
        return EditClauses.command(text)
                || DISPLAY.matcher(first).matches()
                || GROUP.matcher(first).matches()
                || io.staffos.agent.nlq.EditedDivision.command(first)
                || OVERWRITE.matcher(first).matches()
                || unsupported(text)
                || EditLanguage.limit(first) != null
                || first.matches(LEXICON.expand("^(?:从|由).+(?:{{command.revise}}).+"))
                || first.matches("^(?:从|由|按|再按)?.*(?:长[到往]短|短[到往]长)(?:排|排序|排列|列出|看)?$")
                || first.matches("^(?:换|看|切到|切换到|统计范围改为).+") && EditPeriod.command(first)
                || first.matches(
                        LEXICON.expand(
                                "^(?:{{command.select}})(?!(?:{{filter.negation}})).+(?:的(?:记录|部分|结果)?|状态|阶段|类别)$"))
                || EditRanking.direction(first) != null
                || SpokenOrder.direction(first) != null
                        && first.matches(LEXICON.expand("^(?:{{command.order}}).*"));
    }

    static boolean namesMetric(String text, SemanticModel model, Scope scope) {
        var matcher = VIEW.matcher(first(text));
        if (!matcher.matches() || explanation(text)) {
            return false;
        }
        String name = matcher.group(1).strip();
        return model.metrics().stream()
                .anyMatch(m ->
                        (m.name().equalsIgnoreCase(name)
                                        || m.synonyms().stream()
                                                .anyMatch(a -> a.equalsIgnoreCase(name)))
                                && SemanticSearch.queryable(model, m, scope));
    }

    /** 只能显式重设整个未完成的单一筛选。前次还含日期或分组时，要求完整重述。 */
    static boolean restatesFilter(EditHistory state, String text) {
        var pending = state.pending();
        if (pending == null
                || !state.directlyAfterAnswer()
                || !pending.payload().containsKey("editSource")
                || !OVERWRITE.matcher(first(text)).matches()) {
            return false;
        }
        var failed = pending.payload().get("text");
        return failed instanceof String s
                && FILTER.matcher(s).matches()
                && !s.matches(
                        LEXICON.expand(
                                ".*(?:分组|分开|排名|排序|前[一二两三四五六七八九十0-9]|{{edit.qualifier}}|[0-9]月).*"));
    }

    static String normalize(String word) {
        var overwrite = OVERWRITE.matcher(word);
        if (overwrite.matches()) {
            return "只看" + overwrite.group(1).replaceFirst("^(?:只看|只取|限定)", "");
        }
        var date = EditClauses.period(word);
        if (date != null) {
            return date;
        }
        // 目标开头的单个字不能决定是名次还是成员。只为完整的排名语法保留操作符。
        String selection = word.replaceFirst(LEXICON.expand("^(?:{{filter.restrict}})"), "");
        if (!selection.equals(word) && !selection.isBlank() && !EditRanking.position(selection)) {
            word = "只看" + selection;
        }
        return word.replaceFirst(
                        LEXICON.expand("^(?:从|由)(.+?)(?:{{command.switch}})(.+)$"), "$1换成$2")
                .replaceFirst("^(?:改为|改成|换成)(?:统计|显示)", "指标改为")
                .replaceFirst("^(?:不分组|不拆分|不再细分|取消分组)了?$", "取消分组")
                .replaceFirst("^(?:再增加|再加上?|追加|新增|增加)(?!按|一层)(.+?)分组$", "再按$1分组")
                .replaceFirst("^再(?:去掉|剔除|移除|删除)", "去掉")
                .replaceFirst("^(?:看看|看)(?:一下)?", "改看")
                .replaceFirst("^(?:重新按|改按|换为按)", "改为按")
                .replaceFirst(
                        LEXICON.expand(
                                "^((?:(?:再|改为|改成|换成))?按照?.+?)(?:来|分别)?(?:{{group.show}})(?:一下|出来)?$"),
                        "$1分组")
                .replaceFirst("^(?:不再分组|去掉全部分组|取消所有分组|取消按组统计)$", "取消分组")
                .replaceFirst(
                        "^(?:其余|其他|其它)(?:的)?(?:筛选|条件|分组和时间|限制)?(?:都|均)?(?:保持|维持)?(?:原样|不变|保留)$",
                        "其他条件不变");
    }

    static String reason(String text, long source) {
        if (source == 0) {
            return "没有可安全恢复的查询，请完整说明指标、日期和条件。";
        }
        String cause = "无法完整沿用原有口径";
        if (EditRanking.looksLike(text) || text.matches(".*(?:排名|名次|升序|降序|排序|从.+到.+排|由.+到.+排).*")) {
            cause = "无法确认排序依据、方向或名次，请明确排序指标和要保留的条数";
        }
        if (unsupported(text)) {
            if (text.contains("去重")) {
                cause = "无法核实去重对象和身份键";
            } else if (text.matches(".*(?:关联|联表|连接到).*")) {
                cause = "无法核实关联键、关系方向和取数范围";
            } else {
                cause = "无法核实原始单位、目标单位和换算依据";
            }
        }
        return cause + "，本轮修改未生效。请用“重新说明修改：…”完整说明要改的条件，或发送“放弃未生效的修改”后继续。";
    }
}

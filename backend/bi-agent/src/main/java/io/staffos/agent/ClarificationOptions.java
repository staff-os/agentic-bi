package io.staffos.agent;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.ParseOutcome.Clarify;
import io.staffos.agent.nlq.ParseOutcome.Clarify.Option;
import io.staffos.agent.nlq.QueryRequirements;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** 各个入口共用的候选检查。只按当前模型试编译，最终点选仍须校验会话和数据范围。 */
public final class ClarificationOptions {
    private ClarificationOptions() {}

    static Clarify prepare(
            String message,
            Clarify c,
            SemanticModel model,
            Scope scope,
            Turn turn,
            RuleBasedQuestionParser rules,
            QueryService queries) {
        if (turn.previous() != null
                && "replace".equals(c.kind())
                && message.equals(c.text())
                && !c.options().isEmpty()
                && c.options().stream().allMatch(o -> o.value().matches("按.{1,60}拆开"))) {
            c = withContext(message, c, model, scope, turn, rules, queries);
        }
        c = OutputRequirements.metricChoices(message, c, model, scope, rules, queries);
        return allowed(message, c, model, scope, queries);
    }

    /** 兼容性建议本身已经通过试编译，再按与点击相同的规则排除会丢失关键要求的选项。 */
    public static Clarify allowed(
            String message, Clarify c, SemanticModel model, Scope scope, QueryService queries) {
        return (Clarify) OutputRequirements.check(message, c, model, scope, queries);
    }

    /** 看板只传改写后的文本，没有会话绑定。必须能单独解析成可查询的组件。 */
    public static Clarify widget(
            String message, Clarify c, SemanticModel model, Scope scope, QueryService queries) {
        var rules = new RuleBasedQuestionParser(queries);
        var checked = prepare(message, c, model, scope, Turn.NEW, rules, queries);
        if (checked.options().isEmpty()) {
            return checked;
        }
        var valid = new ArrayList<Option>();
        for (var text : checked.questions(message)) {
            if (text.equals(message)) {
                continue;
            }
            try {
                if (rules.parse(text, model, scope) instanceof ParseOutcome.Understood parsed
                        && OutputRequirements.check(text, parsed, model, queries.today())
                                instanceof ParseOutcome.Understood u) {
                    queries.compile(u.query(), model, scope);
                    valid.add(new Option(text, text));
                }
            } catch (BiException ignored) {
                // 看板不能表达仍依赖上文或不支持当前分组的选项。
            }
        }
        return replace(message, checked, valid);
    }

    /** “按渠道拆开”只是对上一份结果的修改。明确展示将使用的时间、筛选与指标。 */
    private static Clarify withContext(
            String message,
            Clarify c,
            SemanticModel model,
            Scope scope,
            Turn turn,
            RuleBasedQuestionParser rules,
            QueryService queries) {
        var valid = new ArrayList<Option>();
        for (var o : c.options()) {
            try {
                if (!(rules.parse(o.value(), model, scope, new Turn(turn.previous(), null))
                                instanceof ParseOutcome.Understood u)
                        || u.followUp() == null) {
                    continue;
                }
                String text = FrameText.standalone(u.frame(), model);
                if (text.length() > 200
                        || !(rules.frame(text, model, scope)
                                instanceof ParseOutcome.Understood standalone)
                        || !standalone.frame().toMap().equals(u.frame().toMap())) {
                    continue;
                }
                queries.compile(standalone.query(), model, scope);
                valid.add(new Option(text, text));
            } catch (BiException ignored) {
                // 无法把已确认的条件完整带入时，不能拿一条只有分组的问句重问。
            }
        }
        return replace(message, c, valid);
    }

    /** 只处理整句、单一的切换指令。“换成”在这里是动词，不是价格换算。 */
    static boolean alternative(
            String message, String token, String suggestion, SemanticModel model) {
        if (!message.equals(token) || message.length() > 200) {
            return false;
        }
        if (message.startsWith("换成")) {
            String name = message.substring(2);
            return model.metrics().stream()
                    .anyMatch(m ->
                            (m.name().equals(name) || m.synonyms().contains(name))
                                    && suggestion.contains(m.name())
                                    && !QueryRequirements.wouldDrop(name, suggestion));
        }
        var by = Pattern.compile("^(.*?)按([\\p{IsHan}]{1,16})拆开$").matcher(message);
        if (!by.matches()
                || by.group(2).matches(".*[只不未和与及或且].*")
                || QueryRequirements.wouldDrop(by.group(2), "")) {
            return false;
        }
        String kept = by.group(1);
        if (kept.isBlank()) {
            return model.dimensions().stream().anyMatch(d -> d.name().equals(by.group(2)));
        }
        return kept.equals(suggestion.replace("的", ""))
                && model.metrics().stream().anyMatch(m -> kept.endsWith(m.name()));
    }

    /** 同一选择链中不允许改写回已问过的文字。维度和同名指标按标识消歧，不依赖文字变化。 */
    static Clarify progress(
            String original, Clarify c, List<SessionEvent> log, SemanticModel model, Scope scope) {
        if (!"replace".equals(c.kind()) || c.options().isEmpty() || c.text().isBlank()) {
            return c;
        }
        var seen = new HashSet<String>();
        for (int i = log.size() - 1; i >= 0; i--) {
            var e = log.get(i);
            if (EventType.ANSWER.equals(e.type())
                    || EventType.ERROR.equals(e.type())
                    || EventType.DIALOGUE.equals(e.type())) {
                break;
            }
            if (!EventType.USER_MESSAGE.equals(e.type())) {
                continue;
            }
            if (!e.payload().containsKey("choiceRef")) {
                break;
            }
            seen.add(String.valueOf(e.payload().get("text")));
        }

        var valid =
                c.options().stream()
                        .filter(o ->
                                o.value().equals(c.text())
                                        ? new Turn.Choice(c.kind(), c.text(), o.value(), o.label())
                                                .selectsMetric(model, scope)
                                        : !seen.contains(original.replace(c.text(), o.value())))
                        .toList();
        if (valid.size() == c.options().size()) {
            return c;
        }
        return filtered(original, c, c.text(), valid);
    }

    private static Clarify replace(String message, Clarify c, List<Option> valid) {
        return filtered(message, c, message, valid);
    }

    private static Clarify filtered(String message, Clarify c, String text, List<Option> valid) {
        if (valid.isEmpty()) {
            return new Clarify(
                    "无法在保留条件的同时完成改问，请编辑原问题，明确指标和范围。",
                    "revise",
                    message,
                    List.of(),
                    false,
                    c.recall(),
                    c.reason());
        }
        return new Clarify(
                c.question(), "replace", text, valid, c.modelMayAnswer(), c.recall(), c.reason());
    }
}

package io.staffos.agent;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.BiException;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** 重写原问之前核对该会话最近一次对应的澄清，并对旧选项重跑当前的条件保留规则。 */
final class ChoiceReplay {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ChoiceReplay() {}

    record Resolved(String text, Turn.@Nullable Choice choice) {}

    /** 相同文案可能已经改指另一版指标或成员。只在原授权和原目录版本内沿用选项。 */
    static String catalog(SemanticModel model, Scope scope) {
        return Hashing.sha256(model.version() + ":" + scope.permissionFingerprint());
    }

    /** 仅保留供反查服务端选项的摘要，避免在提问事件中重复写入问句、维度和指标。 */
    static String reference(Turn.Choice choice, SemanticModel model, Scope scope) {
        return Hashing.sha256(
                JSON.writeValueAsString(
                        java.util.Arrays.asList(
                                model.version(),
                                scope.permissionFingerprint(),
                                choice.kind(),
                                choice.text(),
                                choice.value(),
                                choice.label())));
    }

    static @Nullable Resolved resolve(
            SessionEvent user,
            String original,
            Scope scope,
            AgentService.Ask how,
            Dialogue dialogue) {
        var choice = how.choice();
        if (choice == null) {
            return new Resolved(EditIntent.question(original), null);
        }
        var model = dialogue.semantics().current(scope);
        boolean outside = outsideScope(choice, how.datasets());
        var history =
                outside ? List.<SessionEvent>of() : dialogue.events().after(user.sessionId(), 0);
        var prior =
                outside
                        ? null
                        : confirmed(
                                user,
                                original,
                                choice,
                                history,
                                model,
                                scope,
                                dialogue.queries(),
                                how.datasets());
        if (prior == null) {
            dialogue.clarify(
                    user.sessionId(),
                    original,
                    new ParseOutcome.Clarify(
                            "该选项已失效或会改变未确认的条件。请编辑原问题，重新确认范围和口径。", "revise", original, List.of()));
            return null;
        }
        // 只对已经通过本轮回放核验的选项登记来源，不将失效选择计为解决。
        if (!DatasetChoices.KIND.equals(choice.kind())) {
            int index = offer(history, history.size(), user.seq(), original);
            if (index >= 0) {
                dialogue.events().selectionFrom(history.get(index));
            }
        }
        // 即使调用方传入过往绑定，也仅使用本次从服务端事件重建的选择。
        return new Resolved(
                rewrite(original, choice),
                new Turn.Choice(
                        choice.kind(), choice.text(), choice.value(), choice.label(), prior));
    }

    private static String rewrite(String original, Turn.Choice choice) {
        return "value".equals(choice.kind())
                ? EditIntent.question(original)
                : Turn.rewrite(original, choice);
    }

    private static boolean outsideScope(Turn.Choice choice, List<String> scope) {
        return DatasetChoices.KIND.equals(choice.kind())
                && !scope.isEmpty()
                && !scope.contains(choice.value());
    }

    private static @Nullable List<Turn.Choice> confirmed(
            SessionEvent user,
            String original,
            Turn.Choice choice,
            List<SessionEvent> history,
            SemanticModel model,
            Scope scope,
            QueryService queries,
            List<String> datasets) {
        if (DatasetChoices.KIND.equals(choice.kind())) {
            return List.of();
        }
        if (choice.value() == null
                || choice.value().isBlank()
                || choice.text() == null
                || !List.of("replace", "append", "value").contains(choice.kind())) {
            return null;
        }
        int index = offer(history, history.size(), user.seq(), original);
        if (index >= 0 && !matches(history.get(index).payload(), choice)) {
            return null;
        }
        if (index >= 0 && history.get(index).payload().get("resumeFrom") instanceof Number from) {
            var state = EditHistory.before(history, user.seq());
            var pending = state.pending();
            if (state.source() != from.longValue()
                    || pending == null
                    || pending.seq() != history.get(index).seq()
                    || Boolean.TRUE.equals(user.payload().get("fresh"))
                    || !state.reusable(queries, scope, datasets)) {
                return null;
            }
        }
        if ("value".equals(choice.kind())
                && index < 0
                && !valueSlot(
                        original, choice, DatasetLimits.limitTo(model, datasets), scope, queries)) {
            return null;
        }
        if ("replace".equals(choice.kind())
                && !allowed(
                        original,
                        choice,
                        index >= 0,
                        DatasetLimits.limitTo(model, datasets),
                        scope,
                        queries)) {
            return null;
        }
        return bindings(history, index, user, model, scope, original);
    }

    /** 只沿着上轮选项的实际改写回溯。独立重问或没有选择凭据时止步。 */
    private static @Nullable List<Turn.Choice> bindings(
            List<SessionEvent> history,
            int index,
            SessionEvent user,
            SemanticModel model,
            Scope scope,
            String original) {
        var prior = new ArrayList<Turn.Choice>();
        while (index >= 0) {
            var offer = history.get(index).payload();
            if (offer.containsKey("choiceScope")
                    && !catalog(model, scope).equals(offer.get("choiceScope"))) {
                return null;
            }
            int before = userBefore(history, index);
            if (before < 0) {
                return null;
            }
            var previous = history.get(before);
            if (!Objects.equals(
                    previous.payload().get("datasets"), user.payload().get("datasets"))) {
                return null;
            }
            if (!previous.payload().containsKey("choiceRef")
                    || !(previous.payload().get("text") instanceof String text)) {
                break;
            }
            int source = offer(history, before, previous.seq(), text);
            if (source < 0) {
                break;
            }
            var saved = selectedChoice(previous, history.get(source), model, scope);
            if (saved == null || !original.equals(rewrite(text, saved))) {
                return null;
            }
            prior.add(saved);
            original = text;
            index = source;
        }
        return prior;
    }

    /** 旧客户端可能在新会话发送局部取值选择。只有当前范围仍能生成完全相同的选项才接受。 */
    private static boolean valueSlot(
            String original,
            Turn.Choice choice,
            SemanticModel model,
            Scope scope,
            QueryService queries) {
        try {
            return new RuleBasedQuestionParser(queries).frame(original, model, scope)
                            instanceof ParseOutcome.Clarify c
                    && c.kind().equals(choice.kind())
                    && c.text().equals(choice.text())
                    && c.options()
                            .contains(
                                    new ParseOutcome.Clarify.Option(
                                            choice.label(), choice.value()));
        } catch (BiException refused) {
            return false;
        }
    }

    private static boolean allowed(
            String original,
            Turn.Choice choice,
            boolean offered,
            SemanticModel model,
            Scope scope,
            QueryService queries) {
        if (choice.text().isBlank() || !original.contains(choice.text())) {
            return false;
        }
        // 客户端可直接带已选择的局部指标。整句改写必须有当前会话中对应的服务端选项。
        if (!offered && !metricSlot(original, choice, model, scope)) {
            return false;
        }
        var proposed =
                new ParseOutcome.Clarify(
                        "",
                        "replace",
                        choice.text(),
                        List.of(new ParseOutcome.Clarify.Option(choice.label(), choice.value())));
        return OutputRequirements.check(original, proposed, model, scope, queries)
                        instanceof ParseOutcome.Clarify checked
                && "replace".equals(checked.kind())
                && checked.options().equals(proposed.options());
    }

    /** 无本轮选项记录的旧客户端只能改一个指标词。已识别的成员、维度和相邻条件不可一起替换。 */
    private static boolean metricSlot(
            String original, Turn.Choice choice, SemanticModel model, Scope scope) {
        String token = choice.text();
        if (original.equals(token)
                || original.indexOf(token) != original.lastIndexOf(token)
                || model.metrics().stream()
                        .noneMatch(m ->
                                (m.name().equals(choice.value())
                                                || m.synonyms().contains(choice.value()))
                                        && SemanticSearch.queryable(model, m, scope))) {
            return false;
        }
        return new SemanticSearch()
                .mentions(model, token, scope).stream()
                        .allMatch(hit ->
                                hit.kind() == SemanticSearch.Kind.METRIC
                                        && hit.matchedText().equalsIgnoreCase(token));
    }

    private static boolean matches(Map<String, Object> payload, Turn.Choice choice) {
        if (!choice.kind().equals(payload.get("kind"))
                || !choice.text().equals(payload.get("text"))) {
            return false;
        }
        var options = JSON.valueToTree(payload.get("options"));
        for (var option : options) {
            if (choice.value().equals(option.path("value").asString(""))
                    && Objects.equals(choice.label(), option.path("label").asString(""))) {
                return true;
            }
        }
        return false;
    }

    static boolean selected(
            SessionEvent user, SessionEvent offered, SemanticModel model, Scope scope) {
        return selectedChoice(user, offered, model, scope) != null;
    }

    private static Turn.@Nullable Choice selectedChoice(
            SessionEvent user, SessionEvent offered, SemanticModel model, Scope scope) {
        var p = offered.payload();
        if (user.seq() <= offered.seq()
                || !user.sessionId().equals(offered.sessionId())
                || !EventType.CLARIFICATION.equals(offered.type())
                || !Objects.equals(user.payload().get("text"), p.get("original"))
                || !(user.payload().get("choiceRef") instanceof String ref)
                || !(p.get("kind") instanceof String kind)
                || !(p.get("text") instanceof String text)) {
            return null;
        }
        for (var option : JSON.valueToTree(p.get("options"))) {
            var c =
                    new Turn.Choice(
                            kind,
                            text,
                            option.path("value").asString(""),
                            option.path("label").asString(""));
            if (reference(c, model, scope).equals(ref)) {
                return c;
            }
        }
        return null;
    }

    private static int offer(List<SessionEvent> history, int before, long seq, String original) {
        for (int i = before - 1; i >= 0; i--) {
            var prior = history.get(i);
            if (prior.seq() < seq
                    && EventType.CLARIFICATION.equals(prior.type())
                    && original.equals(prior.payload().get("original"))) {
                return i;
            }
        }
        return -1;
    }

    private static int userBefore(List<SessionEvent> history, int i) {
        for (int j = i - 1; j >= 0; j--) {
            var prior = history.get(j);
            if (EventType.USER_MESSAGE.equals(prior.type())) {
                return j;
            }
        }
        return -1;
    }
}

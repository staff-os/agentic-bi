package io.staffos.agent;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;

/** 重写原问之前核对该会话最近一次对应的澄清，并对旧选项重跑当前的条件保留规则。 */
final class ChoiceReplay {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ChoiceReplay() {}

    static @org.jspecify.annotations.Nullable String resolve(
            SessionEvent user,
            String original,
            Scope scope,
            AgentService.Ask how,
            Dialogue dialogue) {
        var choice = how.choice();
        if (choice == null) {
            return EditIntent.question(original);
        }
        if (outsideScope(choice, how.datasets())
                || !allowed(
                        user,
                        original,
                        choice,
                        dialogue.events(),
                        DatasetLimits.limitTo(dialogue.semantics().current(scope), how.datasets()),
                        scope)) {
            dialogue.clarify(
                    user.sessionId(),
                    original,
                    new ParseOutcome.Clarify(
                            "该选项已失效或会改变未确认的条件。请编辑原问题，重新确认范围和口径。", "revise", original, List.of()));
            return null;
        }
        return "value".equals(choice.kind())
                ? EditIntent.question(original)
                : Turn.rewrite(original, choice);
    }

    private static boolean outsideScope(Turn.Choice choice, List<String> scope) {
        return DatasetChoices.KIND.equals(choice.kind())
                && !scope.isEmpty()
                && !scope.contains(choice.value());
    }

    private static boolean allowed(
            SessionEvent user,
            String original,
            Turn.Choice choice,
            SessionEventStore events,
            SemanticModel model,
            Scope scope) {
        if (!"replace".equals(choice.kind()) && !"append".equals(choice.kind())) {
            return !"revise".equals(choice.kind());
        }
        if (choice.value() == null || choice.value().isBlank() || choice.text() == null) {
            return false;
        }
        boolean replacement = "replace".equals(choice.kind());
        if (replacement && (choice.text().isBlank() || !original.contains(choice.text()))) {
            return false;
        }
        SessionEvent offered = null;
        var history = events.after(user.sessionId(), 0);
        for (int i = history.size() - 1; i >= 0; i--) {
            var prior = history.get(i);
            var body = prior.payload();
            if (prior.seq() >= user.seq()
                    || !EventType.CLARIFICATION.equals(prior.type())
                    || !original.equals(body.get("original"))) {
                continue;
            }
            if (!matches(body, choice) || !sameScope(user, history, i)) {
                return false;
            }
            offered = prior;
            break;
        }
        boolean allowed = !replacement || validReplacement(offered, original, choice, model, scope);
        if (allowed && offered != null) {
            events.selectionFrom(offered);
        }
        return allowed;
    }

    private static boolean validReplacement(
            @org.jspecify.annotations.Nullable SessionEvent offered,
            String original,
            Turn.Choice choice,
            SemanticModel model,
            Scope scope) {
        // 客户端可直接带已选择的局部指标。整句改写必须有当前会话中对应的服务端选项。
        if (offered == null && !metricSlot(original, choice, model, scope)) {
            return false;
        }
        var proposed =
                new ParseOutcome.Clarify(
                        "",
                        "replace",
                        choice.text(),
                        List.of(new ParseOutcome.Clarify.Option(choice.label(), choice.value())));
        return OutputRequirements.check(original, proposed, model)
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

    private static boolean sameScope(SessionEvent user, List<SessionEvent> history, int i) {
        for (int j = i - 1; j >= 0; j--) {
            var prior = history.get(j);
            if (EventType.USER_MESSAGE.equals(prior.type())) {
                return Objects.equals(
                        prior.payload().get("datasets"), user.payload().get("datasets"));
            }
        }
        return false;
    }
}

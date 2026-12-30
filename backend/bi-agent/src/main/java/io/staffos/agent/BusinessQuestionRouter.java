package io.staffos.agent;

import io.staffos.agent.route.Intent;
import io.staffos.common.Scope;

/** 在派发前区分普通提问与业务对象操作。所有路径共用原有会话占位。 */
public final class BusinessQuestionRouter {
    private final AgentService agent;
    private final QuestionGate activeQuestions;
    private final Dialogue dialogue;

    BusinessQuestionRouter(AgentService agent, QuestionGate activeQuestions, Dialogue dialogue) {
        this.agent = agent;
        this.activeQuestions = activeQuestions;
        this.dialogue = dialogue;
    }

    /** 预判只在本次占位内有效。文件及旧客户端保留普通派发流程。 */
    public QuestionGate.Pending reserveAsk(
            String id,
            String text,
            Scope scope,
            AgentService.Ask how,
            java.util.function.BooleanSupplier business) {
        return reserveTurn(
                id,
                scope,
                () -> {
                    if (!business.getAsBoolean()) {
                        agent.processQuestion(id, text, scope, how, false);
                    }
                });
    }

    /** 表单执行、卡片操作与普通消息使用同一会话占位。 */
    public QuestionGate.Pending reserveTurn(String id, Scope scope, Runnable task) {
        agent.session(id, scope);
        return activeQuestions.reserve(
                id,
                () -> {
                    agent.session(id, scope);
                    task.run();
                });
    }

    /** 仅允许取数问题参与对象候选匹配。 */
    public boolean businessCandidate(String text, Scope scope) {
        if (dialogue.router().forbidsQuery(text) || dialogue.router().mixed(text).isPresent()) {
            return false;
        }
        var intent = dialogue.router().route(text);
        return (intent == Intent.QUERY || intent == Intent.UNKNOWN)
                && !dialogue.verified(text, scope);
    }

    public boolean forbidsBusinessQuery(String text) {
        return dialogue.router().forbidsQuery(text);
    }

    public boolean businessDataRequest(String text) {
        var intent = dialogue.router().route(text);
        return dialogue.router().mixed(text).isPresent()
                || intent == Intent.QUERY
                || intent == Intent.ANALYSIS
                || intent == Intent.REPORT
                || intent == Intent.UNKNOWN;
    }
}

package io.staffos.agent.nlq;

import io.staffos.agent.route.Intent;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Optional;

/** Turns a question into an semq/v1 query, or asks for clarification. */
public interface QuestionParser {
    /** 目录与口径类对话的结构化动作，仅用于引导目录检索与展示，不授予任何取数权限。 */
    record CatalogCue(Action action, String topic, boolean referenceFocus) {
        public enum Action {
            LIST_ALL,
            RECOMMEND,
            DEFINITION,
            DIMENSIONS
        }
    }

    ParseOutcome parse(String question, SemanticModel model, Scope scope);

    /** Returns whether the active parsing path for this request invokes an LLM model. */
    default boolean usesModel(Scope scope, String modelId) {
        return false;
    }

    /** 明确限定单表时可先做有界的列、口径与实体选择，无配置时沿用原路径。 */
    default Optional<ParseOutcome> table(
            String text, SemanticModel model, Scope scope, String dataset, String modelId) {
        return Optional.empty();
    }

    /** 复杂表述只允许模型在有限类别中选择，不接收生成的查询或目录内容。 */
    default Intent classify(String question, Scope scope, String modelId) {
        return Intent.UNKNOWN;
    }

    /** 生成闲聊、帮助或未识别意图的自然回复；未配置模型或不可用时返回空，由目录回退到简洁默认文案。 */
    default Optional<String> converse(Intent intent, String question, Scope scope, String modelId) {
        return Optional.empty();
    }

    /** 识别目录发现或口径问答的动作与主题；未配置模型时返回空，由目录按语义检索与会话焦点兜底。 */
    default Optional<CatalogCue> catalogCue(
            Intent intent, String question, Scope scope, String modelId) {
        return Optional.empty();
    }

    /** 返回当前范围内的推荐指标键，没接入检索时由目录提供名称匹配。 */
    default List<String> recommend(String text, SemanticModel model, Scope scope, String modelId) {
        return List.of();
    }

    /** 在每次请求中选择模型，空标识使用当前场景的默认配置。 */
    default ParseOutcome parse(
            String question,
            SemanticModel model,
            Scope scope,
            Turn turn,
            String modelId,
            boolean analysis) {
        return parse(question, model, scope, turn);
    }

    /**
     * Parses a message of a conversation: with the previous answer's frame a follow-up is merged into
     * it, and a clarification choice settles what was ambiguous. Parsers without context support read
     * the message on its own.
     */
    default ParseOutcome parse(String question, SemanticModel model, Scope scope, Turn turn) {
        return parse(question, model, scope);
    }
}

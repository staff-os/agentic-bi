package io.staffos.app.config;

import io.staffos.agent.nlq.LlmClient;
import io.staffos.agent.nlq.SpringAiLlmClient;
import io.staffos.common.Scope;
import io.staffos.modeling.DescriptionDrafts.TextModel;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** The model a tenant routes analysis to, for texts drafted outside a conversation. */
@Component
class AnalysisModel {
  private final ModelCatalog catalog;
  private final PlatformProperties props;
  private final ObjectProvider<ChatClient.Builder> chat;

  AnalysisModel(
      ModelCatalog catalog, PlatformProperties props, ObjectProvider<ChatClient.Builder> chat) {
    this.catalog = catalog;
    this.props = props;
    this.chat = chat;
  }

  /** Empty when the tenant uses the rule engine for analysis. */
  Optional<TextModel> of(Scope scope) {
    var settings = catalog.read(scope.tenant()).settings();
    String id = catalog.options(settings).routing().analysis();
    if (ModelCatalog.RULES.equals(id)) {
      return Optional.empty();
    }
    LlmClient client =
        ModelCatalog.ENV.equals(id)
            ? deployed(props, chat)
            : catalog.measured(scope.tenant(), ModelCatalog.find(settings, id));
    return Optional.ofNullable(client).map(c -> c::complete);
  }

  /** The model of the deployment configuration; null when it has none. */
  static @Nullable LlmClient deployed(
      PlatformProperties props, ObjectProvider<ChatClient.Builder> chat) {
    var llm = props.llm();
    if (llm == null || !llm.enabled()) {
      return null;
    }
    if (!llm.baseUrl().isBlank()) {
      return new CompatibleLlmClient(
          llm.baseUrl(), llm.model(), llm.apiKey(), llm.timeoutSeconds());
    }
    ChatClient.Builder builder = chat.getIfAvailable();
    return builder == null ? null : new SpringAiLlmClient(builder.build());
  }
}

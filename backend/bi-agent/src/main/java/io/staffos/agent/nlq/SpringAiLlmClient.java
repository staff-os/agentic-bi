package io.staffos.agent.nlq;

import org.springframework.ai.chat.client.ChatClient;

/** {@link LlmClient} over Spring AI's ChatClient; any configured model provider works. */
public final class SpringAiLlmClient implements LlmClient {
    private final ChatClient chat;

    public SpringAiLlmClient(ChatClient chat) {
        this.chat = chat;
    }

    @Override
    public String complete(String system, String user) {
        ModelCallTrace.authorize(-1);
        String content = chat.prompt().system(system).user(user).call().content();
        return content == null ? "" : content;
    }
}

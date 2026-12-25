package io.staffos.agent.nlq;

/** Minimal model call used by the model-based parser; adapters wrap Spring AI ChatClient. */
@FunctionalInterface
public interface LlmClient {
    String complete(String system, String user);
}

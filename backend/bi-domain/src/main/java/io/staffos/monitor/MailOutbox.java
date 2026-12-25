package io.staffos.monitor;

import java.util.List;

/** Hands an e-mail to the outbox relay. */
@FunctionalInterface
public interface MailOutbox {
    default boolean configured(String tenant, String user, Channel channel) {
        return false;
    }

    default void push(
            String item, String tenant, String user, Channel channel, String title, String text) {
        throw new IllegalStateException("未配置企业推送");
    }

    void send(String itemId, String subject, String body, List<String> emails);
}

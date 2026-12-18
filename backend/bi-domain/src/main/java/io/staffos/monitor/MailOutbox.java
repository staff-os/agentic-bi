package io.staffos.monitor;

import java.util.List;

/** Hands an e-mail to the outbox relay. */
@FunctionalInterface
public interface MailOutbox {
  void send(String itemId, String subject, String body, List<String> emails);
}

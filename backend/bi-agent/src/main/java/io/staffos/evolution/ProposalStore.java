package io.staffos.evolution;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Settlement cards and the messages behind them, shared by every instance. */
public interface ProposalStore {

  /** A tenant's cards: those waiting for a decision first, then the latest. */
  List<SettlementCard> list(String tenant);

  Optional<SettlementCard> find(String id);

  /** The latest card of the tenant that proposes the same change. */
  Optional<SettlementCard> latest(String tenant, String fingerprint);

  /** Adds a card; false when an open one already proposes the same change. */
  boolean insert(SettlementCard card, String fingerprint);

  /**
   * Remembers who said it where, once per conversation. The words go away with the conversation.
   */
  void addSource(String cardId, String sessionId, String userId, String words, Instant at);

  /** Replaces a card if nobody changed it since {@code previous} was read; false otherwise. */
  boolean update(SettlementCard next, SettlementCard previous);
}

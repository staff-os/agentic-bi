package io.staffos.evolution;

import java.util.List;
import java.util.Optional;

/** Keeps settlement cards across restarts and instances. Every read is limited to one tenant. */
public interface SettlementCardStore {

    /** Saves a new card, remembering the conversation its evidence comes from. */
    void insert(SettlementCard card, String sessionId);

    /** The tenant's cards, oldest first. */
    List<SettlementCard> list(String tenant);

    Optional<SettlementCard> find(String tenant, String id);

    /** Replaces a card that still has the {@code expected} stored status; false otherwise. */
    boolean update(SettlementCard card, CardStatus expected);

    /** Drops the user's words of a deleted conversation; the proposals stay. */
    void forgetEvidence(String tenant, String sessionId);
}

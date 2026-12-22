package io.staffos.evolution;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Cards in memory, with the same rules as the database. */
final class InMemoryProposalStore implements ProposalStore {
  private record Source(String session, String user, String words) {}

  private final Map<String, SettlementCard> cards = new LinkedHashMap<>();
  private final Map<String, String> fingerprints = new HashMap<>();
  private final Map<String, List<Source>> sources = new HashMap<>();

  private SettlementCard full(SettlementCard c) {
    List<Source> from = sources.getOrDefault(c.id(), List.of());
    return new SettlementCard(
        c.id(),
        c.type(),
        c.title(),
        c.proposal(),
        from.isEmpty() ? null : from.getLast().words(),
        (int) from.stream().map(Source::user).distinct().count(),
        from.size(),
        c.proposedBy(),
        c.status(),
        c.caliber(),
        c.check(),
        c.reviewedBy(),
        c.reviewNote(),
        c.createdAt(),
        c.updatedAt(),
        c.tenant());
  }

  @Override
  public List<SettlementCard> list(String tenant) {
    return cards.values().stream()
        .filter(c -> c.tenant().equals(tenant))
        .sorted(Comparator.comparing((SettlementCard c) -> !c.status().open()))
        .map(this::full)
        .toList();
  }

  @Override
  public Optional<SettlementCard> find(String id) {
    return Optional.ofNullable(cards.get(id)).map(this::full);
  }

  @Override
  public Optional<SettlementCard> latest(String tenant, String fingerprint) {
    return cards.values().stream()
        .filter(c -> c.tenant().equals(tenant))
        .filter(c -> fingerprint.equals(fingerprints.get(c.id())))
        .reduce((a, b) -> b)
        .map(this::full);
  }

  @Override
  public boolean insert(SettlementCard card, String fingerprint) {
    if (latest(card.tenant(), fingerprint).filter(c -> c.status().open()).isPresent()) {
      return false;
    }
    cards.put(card.id(), card);
    fingerprints.put(card.id(), fingerprint);
    return true;
  }

  @Override
  public void addSource(String cardId, String sessionId, String userId, String words, Instant at) {
    List<Source> from = sources.computeIfAbsent(cardId, k -> new ArrayList<>());
    if (from.stream().noneMatch(s -> s.session().equals(sessionId))) {
      from.add(new Source(sessionId, userId, words));
    }
  }

  @Override
  public boolean update(SettlementCard next, SettlementCard previous) {
    SettlementCard now = cards.get(next.id());
    if (now == null
        || now.status() != previous.status()
        || !now.updatedAt().equals(previous.updatedAt())) {
      return false;
    }
    cards.put(next.id(), next);
    return true;
  }
}

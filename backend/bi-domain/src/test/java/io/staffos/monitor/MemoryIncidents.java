package io.staffos.monitor;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class MemoryIncidents implements IncidentStore {
    final Map<String, AlertIncident> all = new LinkedHashMap<>();

    @Override
    public List<AlertIncident> open(String itemId) {
        return all.values().stream()
                .filter(i -> i.itemId().equals(itemId) && i.status() == AlertIncident.Status.OPEN)
                .toList();
    }

    @Override
    public List<AlertIncident> list(String tenant, String user, int limit) {
        return all.values().stream()
                .filter(i -> i.tenant().equals(tenant) && i.user().equals(user))
                .sorted(
                        Comparator.comparing((AlertIncident i) ->
                                        i.status() != AlertIncident.Status.OPEN)
                                .thenComparing(AlertIncident::createdAt, Comparator.reverseOrder()))
                .limit(limit)
                .toList();
    }

    @Override
    public Optional<AlertIncident> find(String id) {
        return Optional.ofNullable(all.get(id));
    }

    @Override
    public void insert(AlertIncident i) {
        all.put(i.id(), i);
    }

    @Override
    public void progress(AlertIncident i) {
        AlertIncident kept = all.get(i.id());
        all.put(i.id(), i.handled(kept.handling(), kept.note(), i.updatedAt()));
    }

    @Override
    public void handle(AlertIncident i) {
        all.put(i.id(), i);
    }

    @Override
    public void deleteOf(String itemId) {
        all.values().removeIf(i -> i.itemId().equals(itemId));
    }

    @Override
    public void purge(Instant before) {
        all.values()
                .removeIf(i ->
                        i.status() != AlertIncident.Status.OPEN && i.updatedAt().isBefore(before));
    }
}

package io.staffos.monitor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class MemoryMonitorStore implements MonitorStore {
    final Map<String, MonitorItem> items = new LinkedHashMap<>();
    final List<MonitorRun> runs = new ArrayList<>();

    @Override
    public List<MonitorItem> list(String tenant) {
        return items.values().stream()
                .filter(i -> "*".equals(tenant) || i.tenant().equals(tenant))
                .toList();
    }

    @Override
    public Optional<MonitorItem> find(String id) {
        return Optional.ofNullable(items.get(id));
    }

    @Override
    public void insert(MonitorItem item) {
        items.put(item.id(), item);
    }

    @Override
    public Optional<MonitorItem> update(MonitorItem item) {
        MonitorItem current = items.get(item.id());
        if (current == null || current.version() != item.version()) {
            return Optional.empty();
        }
        MonitorItem next =
                new MonitorItem(
                        item.id(),
                        item.tenant(),
                        item.owner(),
                        item.name(),
                        item.spec(),
                        item.enabled(),
                        item.pausedReason(),
                        item.failures(),
                        item.lastFired(),
                        item.createdAt(),
                        item.updatedAt(),
                        item.version() + 1);
        items.put(item.id(), next);
        return Optional.of(next);
    }

    @Override
    public void delete(String id) {
        items.remove(id);
    }

    @Override
    public void addRun(MonitorRun run) {
        runs.add(run);
    }

    @Override
    public List<MonitorRun> runs(String itemId, int limit) {
        return runs.stream()
                .filter(r -> r.itemId().equals(itemId))
                .sorted(Comparator.comparing(MonitorRun::createdAt).reversed())
                .limit(limit)
                .toList();
    }
}

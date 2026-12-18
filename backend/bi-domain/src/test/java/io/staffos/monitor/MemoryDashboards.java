package io.staffos.monitor;

import io.staffos.dashboard.DashboardRecord;
import io.staffos.dashboard.DashboardStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class MemoryDashboards implements DashboardStore {
  final Map<String, DashboardRecord> rows = new LinkedHashMap<>();

  @Override
  public List<DashboardRecord> list(String tenant) {
    List<DashboardRecord> out = new ArrayList<>();
    for (DashboardRecord r : rows.values()) {
      if ("*".equals(tenant) || r.tenant().equals(tenant)) {
        out.add(r);
      }
    }
    return out;
  }

  @Override
  public Optional<DashboardRecord> find(String id) {
    return Optional.ofNullable(rows.get(id));
  }

  @Override
  public void insert(DashboardRecord r) {
    rows.put(r.id(), r);
  }

  @Override
  public boolean update(DashboardRecord r) {
    DashboardRecord current = rows.get(r.id());
    if (current == null || current.version() != r.version()) {
      return false;
    }
    rows.put(
        r.id(),
        new DashboardRecord(
            r.id(),
            r.tenant(),
            r.owner(),
            r.visibility(),
            r.draft(),
            r.published(),
            r.publishedVersion(),
            r.publishedAt(),
            r.publishedBy(),
            r.status(),
            r.createdAt(),
            r.updatedBy(),
            r.updatedAt(),
            r.version() + 1));
    return true;
  }

  @Override
  public void delete(String id) {
    rows.remove(id);
  }
}

package io.staffos.dashboard;

import java.util.List;
import java.util.Optional;

/** Persistence for dashboards. */
public interface DashboardStore {

  /** Dashboards of a tenant; {@code "*"} lists every tenant's. */
  List<DashboardRecord> list(String tenant);

  Optional<DashboardRecord> find(String id);

  void insert(DashboardRecord r);

  /**
   * Replaces the record if its stored version is still {@code r.version()}; the stored version
   * becomes {@code r.version() + 1}.
   *
   * @return false when someone else saved first
   */
  boolean update(DashboardRecord r);

  void delete(String id);
}

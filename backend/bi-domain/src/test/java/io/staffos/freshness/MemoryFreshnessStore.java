package io.staffos.freshness;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class MemoryFreshnessStore implements FreshnessStore {
  final Map<String, FreshnessState> states = new LinkedHashMap<>();
  final Map<String, Long> versions = new HashMap<>();
  final Map<String, SyncSchedule> schedules = new LinkedHashMap<>();
  final Set<String> notices = new HashSet<>();
  final Map<String, JoinKeyState> joinKeys = new HashMap<>();

  @Override
  public Optional<JoinKeyState> joinKeys(String dataset) {
    return Optional.ofNullable(joinKeys.get(dataset));
  }

  @Override
  public void save(JoinKeyState state) {
    joinKeys.put(state.dataset(), state);
  }

  @Override
  public Optional<FreshnessState> find(String dataset) {
    return Optional.ofNullable(states.get(dataset));
  }

  @Override
  public List<FreshnessState> states() {
    return new ArrayList<>(states.values());
  }

  @Override
  public void save(FreshnessState state) {
    states.put(state.dataset(), state);
  }

  @Override
  public long version(String dataSource) {
    return versions.getOrDefault(dataSource, 0L);
  }

  @Override
  public long bump(String dataSource) {
    return versions.merge(dataSource, 1L, Long::sum);
  }

  @Override
  public Optional<SyncSchedule> schedule(String tenant, String dataSource) {
    return Optional.ofNullable(schedules.get(tenant + "/" + dataSource));
  }

  @Override
  public List<SyncSchedule> schedules() {
    return new ArrayList<>(schedules.values());
  }

  @Override
  public void saveSchedule(SyncSchedule schedule) {
    schedules.put(schedule.tenant() + "/" + schedule.dataSource(), schedule);
  }

  @Override
  public boolean claimNotice(String tenant, String dataset, LocalDate day, Instant at) {
    return notices.add(tenant + "/" + dataset + "/" + day);
  }
}

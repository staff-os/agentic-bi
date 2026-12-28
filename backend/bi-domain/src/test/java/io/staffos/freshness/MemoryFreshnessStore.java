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
import org.jspecify.annotations.Nullable;

final class MemoryFreshnessStore implements FreshnessStore {
    final Map<String, FreshnessState> states = new LinkedHashMap<>();
    final Map<String, Long> versions = new HashMap<>();
    final Map<String, SyncSchedule> schedules = new LinkedHashMap<>();
    final Set<String> notices = new HashSet<>();
    final Map<String, SyncRun> runs = new HashMap<>();
    private final MemoryDataSourceStore sources;

    MemoryFreshnessStore(MemoryDataSourceStore sources) {
        this.sources = sources;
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
    public List<SyncProgress> syncProgress(String tenant, @Nullable String key) {
        List<SyncProgress> result = new ArrayList<>();
        for (var source : sources.list(tenant)) {
            SyncRun run = runs.get(source.key());
            if (run != null && (key == null || key.equals(source.key()))) {
                result.add(new SyncProgress(source.key(), run.state(), run.startedAt()));
            }
        }
        return result;
    }

    @Override
    public Optional<SyncRun> syncRun(String dataSource) {
        return Optional.ofNullable(runs.get(dataSource));
    }

    @Override
    public boolean claimSync(SyncRun run, Instant staleBefore) {
        SyncRun old = runs.get(run.dataSource());
        if (old != null
                && old.state() == SyncRun.State.RUNNING
                && !old.startedAt().isBefore(staleBefore)) {
            return false;
        }
        runs.put(run.dataSource(), run);
        return true;
    }

    @Override
    public void finishSync(SyncRun run) {
        runs.computeIfPresent(
                run.dataSource(), (k, old) -> old.startedAt().equals(run.startedAt()) ? run : old);
    }

    @Override
    public boolean claimNotice(String tenant, String dataset, LocalDate day, Instant at) {
        return notices.add(tenant + "/" + dataset + "/" + day);
    }
}

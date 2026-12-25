package io.staffos.monitor;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

final class MemoryAnalysisLog implements AnalysisLog {
    record Row(
            String person,
            LocalDate day,
            Instant at,
            AlertAnalyst.@Nullable State verdict,
            @Nullable String text) {}

    final Map<String, Row> rows = new LinkedHashMap<>();

    private static String key(String tenant, String user, String finding) {
        return tenant + "/" + user + "/" + finding;
    }

    @Override
    public Optional<Entry> find(String tenant, String user, String finding) {
        return Optional.ofNullable(rows.get(key(tenant, user, finding)))
                .map(r -> new Entry(r.text(), r.verdict()));
    }

    @Override
    public boolean begin(
            String tenant, String user, String finding, LocalDate day, Instant at, int limit) {
        String person = tenant + "/" + user;
        long today =
                rows.values().stream()
                        .filter(r -> r.person().equals(person) && r.day().equals(day))
                        .count();
        return today < limit
                && rows.putIfAbsent(
                                key(tenant, user, finding), new Row(person, day, at, null, null))
                        == null;
    }

    @Override
    public void finish(
            String tenant, String user, String finding, AlertAnalyst.State verdict, String text) {
        rows.computeIfPresent(
                key(tenant, user, finding),
                (k, r) -> new Row(r.person(), r.day(), r.at(), verdict, text));
    }

    @Override
    public void drop(String tenant, String user, String finding) {
        rows.remove(key(tenant, user, finding));
    }

    @Override
    public void purge(Instant before) {
        rows.values().removeIf(r -> r.at().isBefore(before));
    }
}

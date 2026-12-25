package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.result.DataFreshness;
import io.staffos.query.result.QueryResult;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Data versions key the result cache, and results carry the datasets' current freshness. */
class FreshnessHooksTest {
    private static final QueryFixture F = QueryFixture.shared();
    private static final String Q =
            "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_n_days','n':7}}}";

    private final AtomicInteger version = new AtomicInteger();
    private final AtomicReference<String> status = new AtomicReference<>("FRESH");
    private final QueryService service =
            new QueryService(
                    F.semantics,
                    F.compiler,
                    new JdbcQueryExecutor(Map.of("warehouse", F.dataSource)),
                    new ResultCache(Clock.systemUTC(), Duration.ofMinutes(10), 10),
                    new ResultStore(10),
                    QueryLimits.DEFAULTS,
                    ObservationRegistry.NOOP,
                    ds -> ds + ":" + version.get(),
                    (tenant, datasets) ->
                            datasets.stream()
                                    .map(d ->
                                            new DataFreshness(
                                                    d,
                                                    d + " 名",
                                                    LocalDate.of(2026, 12, 14),
                                                    status.get(),
                                                    null,
                                                    null))
                                    .toList());

    private QueryResult run() {
        return service.execute(io.staffos.query.Q.of(Q), DemoModel.analyst("fh", "华东"));
    }

    @Test
    void aNewDataVersionMissesTheCache() {
        assertThat(run().cached()).isFalse();
        assertThat(run().cached()).isTrue();
        version.incrementAndGet();
        assertThat(run().cached()).isFalse();
    }

    @Test
    void cachedResultsCarryTheCurrentFreshness() {
        QueryResult first = run();
        assertThat(first.freshness()).extracting(DataFreshness::status).containsOnly("FRESH");
        status.set("LATE");
        QueryResult again = run();
        assertThat(again.cached()).isTrue();
        assertThat(again.freshness()).isNotEmpty().allMatch(DataFreshness::late);
        assertThat(again.freshness().getFirst().latest()).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(again.withFreshness(List.of()).freshness()).isEmpty();
    }
}

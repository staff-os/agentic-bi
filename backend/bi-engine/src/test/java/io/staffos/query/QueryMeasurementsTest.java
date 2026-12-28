package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.BiException;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class QueryMeasurementsTest {
    private static final String BASE =
            "{'metrics':['gmv'],'dimensions':['province'],'time':{'range':{'relative':'last_week'}}";
    private final List<Observation.Context> measurements = new ArrayList<>();

    private QueryService service(boolean failing) {
        var registry = ObservationRegistry.create();
        registry.observationConfig()
                .observationHandler(
                        new ObservationHandler<Observation.Context>() {
                            @Override
                            public boolean supportsContext(Observation.Context context) {
                                return true;
                            }

                            @Override
                            public void onStop(Observation.Context context) {
                                measurements.add(context);
                                if (failing) {
                                    throw new IllegalStateException("观测服务不可用");
                                }
                            }
                        });
        var fixture = QueryFixture.shared();
        return new QueryService(
                fixture.semantics,
                fixture.compiler,
                new JdbcQueryExecutor(name -> Optional.of(fixture.dataSource), registry),
                new ResultCache(Clock.systemUTC(), Duration.ofMinutes(2), 10),
                new ResultStore(10),
                QueryLimits.DEFAULTS,
                registry);
    }

    private List<String> tags(String name, String key) {
        return measurements.stream()
                .filter(c -> name.equals(c.getName()))
                .map(c -> c.getLowCardinalityKeyValue(key).getValue())
                .toList();
    }

    @Test
    void cacheHitsRequireSuccessfulSharingAndDoNotCountAsDatabaseCalls() {
        var query = service(false);
        var user = DemoModel.analyst("private-marker", "华东");
        var ordinary = Q.of(BASE + "}");
        assertThatThrownBy(() -> query.execute(Q.of(BASE + ",'options':{'cache':'only'}}"), user))
                .isInstanceOf(BiException.class);
        assertThat(query.execute(ordinary, user).cached()).isFalse();
        assertThat(query.execute(ordinary, user).cached()).isTrue();
        assertThat(query.execute(Q.of(BASE + ",'options':{'cache':'bypass'}}"), user).cached())
                .isFalse();
        assertThat(tags("bi.query.request", "result")).containsExactly("error", "ok", "ok", "ok");
        assertThat(tags("bi.query.cache", "result"))
                .containsExactly("only_miss", "miss", "hit", "bypass");
        assertThat(tags("bi.query", "result")).containsExactly("ok", "ok");
        assertThat(tags("bi.query.stage", "stage"))
                .contains("share", "cache", "compile", "store", "quality")
                .filteredOn(s -> s.equals("connect") || s.equals("execute"))
                .containsExactly("connect", "execute", "connect", "execute");
        measurements.forEach(c -> {
            assertThat(c.getHighCardinalityKeyValues()).isEmpty();
            assertThat(c.getError()).isNull();
            c.getLowCardinalityKeyValues()
                    .forEach(tag -> {
                        assertThat(tag.getKey()).isIn("path", "stage", "result");
                        assertThat(tag.getValue())
                                .doesNotContain("private-marker", "warehouse", "ds_trade", "gmv");
                    });
        });
    }

    @Test
    void observerFailureCannotChangeOrRepeatUncachedQueries() {
        var query = service(true);
        var user = DemoModel.steward("steward");
        var ordinary = Q.of(BASE + "}");
        var model = QueryFixture.shared().semantics.current(user);
        assertThat(query.execute(ordinary, model, user).rows()).isNotEmpty();
        assertThat(query.allRows(ordinary, model, user).rows()).isNotEmpty();
        assertThat(query.analysisPage(ordinary, user).rows()).isNotEmpty();
        assertThat(query.page(ordinary, user).rows()).isNotEmpty();
        assertThat(tags("bi.query.request", "path"))
                .containsExactly("snapshot", "all_rows", "analysis", "page");
        assertThat(tags("bi.query.stage", "stage")).filteredOn("execute"::equals).hasSize(4);
    }
}

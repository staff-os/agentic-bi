package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.RowCondition;
import io.staffos.query.acl.DatasetPolicy.RowRule;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.DatasetPolicy.Unmatched;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.result.QueryResult;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Users share cached results only when they may see the same rows, and each can download them. */
class SharedResultsTest {
    private static final String BY_PROVINCE =
            "{'metrics':['gmv'],'dimensions':['province'],'time':{'range':{'relative':'last_week'}}}";
    private static final String BY_CHANNEL =
            "{'metrics':['order_cnt'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}}}";
    private static final Scope FIRST = DemoModel.analyst("first", "华东");
    private static final Scope SECOND = DemoModel.analyst("second", "华东");

    private static QueryService service(QueryFixture f, int stored) {
        return new QueryService(
                f.semantics,
                f.compiler,
                new JdbcQueryExecutor(Map.of("warehouse", f.dataSource)),
                new ResultCache(Clock.systemUTC(), Duration.ofMinutes(10), 10),
                new ResultStore(stored),
                QueryLimits.DEFAULTS,
                ObservationRegistry.NOOP);
    }

    private static void denied(QueryService service, String id, Scope scope) {
        assertThatThrownBy(() -> service.result(id, scope))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    }

    @Test
    void aCachedResultCanBeDownloadedByTheUserWhoSeesIt() {
        QueryService service = service(QueryFixture.shared(), 10);
        QueryResult first = service.execute(Q.of(BY_PROVINCE), FIRST);
        QueryResult second = service.execute(Q.of(BY_PROVINCE), SECOND);

        assertThat(second.cached()).isTrue();
        assertThat(second.rows()).isEqualTo(first.rows());
        ResultStore.Stored stored = service.result(second.resultId(), SECOND);
        assertThat(stored.owner()).isEqualTo("second");
        assertThat(stored.rows()).hasSize(second.rowCount()).isEqualTo(first.rows());
        assertThat(service.result(first.resultId(), FIRST).owner()).isEqualTo("first");

        // Each user's copy stays their own.
        denied(service, first.resultId(), SECOND);
        denied(service, second.resultId(), FIRST);
    }

    @Test
    void repeatedHitsDoNotCrowdOutStoredResults() {
        QueryService service = service(QueryFixture.shared(), 2);
        QueryResult first = service.execute(Q.of(BY_PROVINCE), FIRST);
        String id = service.execute(Q.of(BY_PROVINCE), SECOND).resultId();
        for (int i = 0; i < 5; i++) {
            assertThat(service.execute(Q.of(BY_PROVINCE), SECOND).resultId()).isEqualTo(id);
        }
        assertThat(service.execute(Q.of(BY_PROVINCE), FIRST).resultId())
                .isEqualTo(first.resultId());
        assertThat(service.result(first.resultId(), FIRST).rows()).isNotEmpty();
        assertThat(service.result(id, SECOND).rows()).isNotEmpty();
    }

    @Test
    void aCachedResultWhoseRowsAreGoneIsQueriedAgain() {
        QueryService service = service(QueryFixture.shared(), 1);
        service.execute(Q.of(BY_PROVINCE), FIRST);
        service.execute(Q.of(BY_CHANNEL), FIRST);

        QueryResult again = service.execute(Q.of(BY_PROVINCE), FIRST);
        assertThat(again.cached()).isFalse();
        assertThat(service.result(again.resultId(), FIRST).rows()).hasSize(again.rowCount());
    }

    @Test
    void usersWithOtherPermissionsOrTenantsDoNotShare() {
        QueryService service = service(QueryFixture.shared(), 10);
        String owned = service.execute(Q.of(BY_PROVINCE), FIRST).resultId();
        Scope otherTenant =
                new Scope(
                        "t2", "w1", "first", FIRST.roles(), FIRST.attributes(), FIRST.clearance());
        for (Scope other : List.of(DemoModel.analyst("south", "华南"), otherTenant)) {
            QueryResult r = service.execute(Q.of(BY_PROVINCE), other);
            assertThat(r.cached()).isFalse();
            assertThat(service.result(r.resultId(), other).tenant()).isEqualTo(other.tenant());
            denied(service, owned, other);
            denied(service, r.resultId(), FIRST);
        }
    }

    /** A row rule can name one user, which roles, attributes and groups do not show. */
    @Test
    void aRowRuleForOneUserKeepsTheirResultsApart() {
        var liveOnly =
                new RowRule(
                        "r1",
                        "只看直播",
                        new Targets(false, List.of("second"), List.of()),
                        List.of(new RowCondition("channel", List.of("直播"), null)));
        var policy =
                new DatasetPolicy(
                        true, Unmatched.ALL, Targets.NOBODY, List.of(liveOnly), List.of());
        var policies =
                new DatasetPolicies() {
                    @Override
                    public Optional<DatasetPolicy> find(String tenant, String dataset) {
                        return dataset.equals("ds_trade") ? Optional.of(policy) : Optional.empty();
                    }

                    @Override
                    public long revision(String tenant) {
                        return 1;
                    }
                };
        QueryService service = service(new QueryFixture(policies, m -> m), 10);
        assertThat(service.execute(Q.of(BY_CHANNEL), FIRST).rows()).hasSize(4);

        QueryResult limited = service.execute(Q.of(BY_CHANNEL), SECOND);
        assertThat(Set.copyOf(limited.rows().stream().map(r -> r.get("channel")).toList()))
                .containsExactly("直播");
        assertThat(service.result(limited.resultId(), SECOND).rows()).hasSize(1);
    }
}

package io.staffos.app.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.exec.QueryScheduler.Kind;
import io.staffos.query.exec.RowSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class FairQueriesTest {
    private final DriverManagerDataSource source =
            new DriverManagerDataSource(
                    "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                    "sa",
                    "");
    private final JdbcClient db = JdbcClient.create(source);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final Scope a = new Scope("a", "w", "alice", Set.of("admin"), Map.of(), 3);
    private final Scope b = new Scope("b", "w", "bob", Set.of("admin"), Map.of(), 3);
    private static final RowSet RESULT = new RowSet(List.of("x"), List.of(Map.of("x", 1)));
    private static final Duration BUDGET = Duration.ofSeconds(90);

    @BeforeEach
    void schema() {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V66__query_fairness.sql"))
                .execute(source);
    }

    @AfterEach
    void close() {
        meters.close();
        db.sql("SHUTDOWN").update();
    }

    private QueryTickets tickets() {
        return new QueryTickets(db, new DataSourceTransactionManager(source));
    }

    private FairQueries scheduler(int global, int tenant, int queue, long ms) {
        return new FairQueries(tickets(), meters, global, tenant, queue, queue, ms);
    }

    @Test
    void anUnconfirmedCompletionCannotReturnDataButMeterFailureIsOptional() {
        var unavailable =
                new QueryTickets(db, new DataSourceTransactionManager(source)) {
                    @Override
                    boolean finish(Job job, String state, long waited, long run, long rows) {
                        throw new org.springframework.dao.DataAccessResourceFailureException("不可用");
                    }
                };
        var failed = new FairQueries(unavailable, meters, 3, 2, 10, 10, 5000);
        assertThatThrownBy(() -> failed.schedule("a", Kind.PAGE, BUDGET, (time, stop) -> RESULT))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("无法分配查询资源");
        var broken =
                new SimpleMeterRegistry() {
                    @Override
                    public io.micrometer.core.instrument.Timer timer(String name, String... tags) {
                        throw new IllegalStateException("采集失败");
                    }
                };
        try {
            var safe = new FairQueries(tickets(), broken, 3, 2, 10, 10, 5000);
            assertThat(safe.schedule("b", Kind.PAGE, BUDGET, (time, stop) -> RESULT))
                    .isEqualTo(RESULT);
            assertThat(monitor(safe).read(b).running()).isZero();
        } finally {
            broken.close();
        }
    }

    @Test
    void watchdogCancelsCrossNodeWhileScheduledWorkIsBlocked() throws Exception {
        var first = scheduler(1, 1, 2, 5000);
        var second = scheduler(1, 1, 2, 5000);
        var active = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var statement = org.mockito.Mockito.mock(java.sql.Statement.class);
        org.mockito.Mockito.doAnswer(
                        invocation -> {
                            cancelled.countDown();
                            return null;
                        })
                .when(statement)
                .cancel();
        first.startWatchdog();
        try (var scheduled = Executors.newSingleThreadScheduledExecutor()) {
            // 同一固定延迟任务线程阻塞在取数里，取消只能由独立看门狗触发。
            var task =
                    scheduled.submit(() ->
                            first.schedule(
                                    "a",
                                    Kind.PAGE,
                                    BUDGET,
                                    (time, stop) -> {
                                        stop.attach(statement);
                                        active.countDown();
                                        hold(cancelled);
                                        return RESULT;
                                    }));
            try {
                assertThat(active.await(10, TimeUnit.SECONDS)).isTrue();
                var remote = monitor(second);
                remote.cancel(a, UUID.fromString(remote.read(a).recent().getFirst().ticket()));
                assertThat(cancelled.await(10, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> task.get(10, TimeUnit.SECONDS))
                        .hasRootCauseInstanceOf(BiException.class);
                assertThat(remote.read(a).running()).isZero();
            } finally {
                cancelled.countDown();
            }
        } finally {
            first.stopWatchdog();
        }
    }

    private QueryResources monitor(FairQueries service) {
        return new QueryResources(db, service, tickets());
    }

    private static void until(BooleanSupplier done) throws Exception {
        for (int i = 0; i < 400; i++) {
            if (done.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("等待调度状态超时");
    }

    private static void hold(CountDownLatch release) {
        try {
            assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void twoNodesShareCapacityAndOneTenantCannotMonopolizeIt() throws Exception {
        var first = scheduler(3, 2, 60, 60000);
        var second = scheduler(3, 2, 60, 60000);
        var views = monitor(second);
        CountDownLatch allBusy = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger peakA = new AtomicInteger();
        AtomicInteger countA = new AtomicInteger();
        List<Future<RowSet>> jobs = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                for (int i = 0; i < 22; i++) {
                    var node = i % 2 == 0 ? first : second;
                    jobs.add(
                            pool.submit(() ->
                                    node.schedule(
                                            "a",
                                            Kind.SEMANTIC,
                                            BUDGET,
                                            (time, stop) -> {
                                                peak.accumulateAndGet(
                                                        running.incrementAndGet(), Math::max);
                                                peakA.accumulateAndGet(
                                                        countA.incrementAndGet(), Math::max);
                                                allBusy.countDown();
                                                hold(release);
                                                countA.decrementAndGet();
                                                running.decrementAndGet();
                                                return RESULT;
                                            })));
                }
                assertThat(allBusy.await(15, TimeUnit.SECONDS)).isTrue();
                until(() -> views.read(a).waiting() >= 10);
                var other =
                        pool.submit(() ->
                                second.schedule(
                                        "b",
                                        Kind.SEMANTIC,
                                        BUDGET,
                                        (time, stop) -> {
                                            peak.accumulateAndGet(
                                                    running.incrementAndGet(), Math::max);
                                            running.decrementAndGet();
                                            return RESULT;
                                        }));
                assertThat(other.get(12, TimeUnit.SECONDS)).isEqualTo(RESULT);
                assertThat(views.read(a).running()).isEqualTo(2);
                assertThat(views.read(b).recent()).hasSize(1);
            } finally {
                release.countDown();
            }
            for (var job : jobs) {
                assertThat(job.get(60, TimeUnit.SECONDS)).isEqualTo(RESULT);
            }
            assertThat(peak.get()).isEqualTo(3);
            assertThat(peakA.get()).isEqualTo(2);
            assertThat(views.read(a).usage().getFirst().completed()).isEqualTo(22);
            assertThat(views.read(a).usage().getFirst().rows()).isEqualTo(22);
            assertThat(views.read(a).running() + views.read(a).waiting()).isZero();
        }
    }

    @Test
    void rotateBetweenLanesAndKeepFifo() throws Exception {
        var first = scheduler(1, 1, 4, 30000);
        var second = scheduler(1, 1, 4, 30000);
        var views = monitor(first);
        var release = new CountDownLatch(1);
        var order = new java.util.concurrent.CopyOnWriteArrayList<String>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var head =
                    pool.submit(() ->
                            first.schedule(
                                    "a",
                                    Kind.PAGE,
                                    BUDGET,
                                    (time, stop) -> {
                                        hold(release);
                                        return RESULT;
                                    }));
            try {
                until(() -> views.read(a).running() == 1);
                for (String name : List.of("a1", "a2", "b1", "b2")) {
                    String tenant = name.substring(0, 1);
                    pool.submit(() ->
                            second.schedule(
                                    tenant,
                                    Kind.PAGE,
                                    BUDGET,
                                    (time, stop) -> {
                                        order.add(name);
                                        return RESULT;
                                    }));
                    until(() ->
                            views.read(tenant.equals("a") ? a : b).waiting()
                                    == Integer.parseInt(name.substring(1)));
                }
                assertThatThrownBy(() ->
                                first.schedule("b", Kind.PAGE, BUDGET, (time, stop) -> RESULT))
                        .isInstanceOf(BiException.class)
                        .hasMessageContaining("队列已满");
            } finally {
                release.countDown();
            }
            head.get();
            until(() -> order.size() == 4);
            assertThat(order).containsExactly("b1", "a1", "b2", "a2");
        }
    }

    @Test
    void rejectsCrossTenantStopAndReleasesAfterTimeoutCancellationOrFailure() throws Exception {
        var first = scheduler(1, 1, 2, 30000);
        var second = scheduler(1, 1, 2, 30000);
        var views = monitor(second);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var head =
                    pool.submit(() ->
                            first.schedule(
                                    "a",
                                    Kind.PAGE,
                                    BUDGET,
                                    (time, stop) -> {
                                        hold(release);
                                        return RESULT;
                                    }));
            try {
                until(() -> views.read(a).running() == 1);
                var pending =
                        pool.submit(() ->
                                second.schedule("b", Kind.PAGE, BUDGET, (time, stop) -> RESULT));
                until(() -> views.read(b).waiting() == 1);
                var ticket = UUID.fromString(views.read(b).recent().getFirst().ticket());
                assertThatThrownBy(() -> views.cancel(a, ticket)).isInstanceOf(BiException.class);
                views.cancel(b, ticket);
                assertThatThrownBy(pending::get).hasRootCauseInstanceOf(BiException.class);
                assertThatThrownBy(() ->
                                second.schedule(
                                        "b",
                                        Kind.SQL,
                                        Duration.ofMillis(120),
                                        (time, stop) -> RESULT))
                        .isInstanceOf(BiException.class)
                        .hasMessageContaining("排队超时");
                views.cancel(a, UUID.fromString(views.read(a).recent().getFirst().ticket()));
                first.poll();
            } finally {
                release.countDown();
            }
            assertThatThrownBy(head::get).hasRootCauseInstanceOf(BiException.class);
        }
        assertThatThrownBy(() ->
                        first.schedule(
                                "a",
                                Kind.PAGE,
                                BUDGET,
                                (time, stop) -> {
                                    throw new IllegalStateException("模拟失败");
                                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(first.schedule("b", Kind.PAGE, BUDGET, (time, stop) -> RESULT))
                .isEqualTo(RESULT);
        assertThat(
                        views.read(b).usage().stream()
                                .mapToLong(QueryResources.ResourceKind::timedOut)
                                .sum())
                .isOne();
        assertThat(views.read(a).running() + views.read(b).running()).isZero();
    }
}

package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.app.store.DashboardVersionMigrationTest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Platform metadata on a real PostgreSQL: Flyway migrations and the event log's sequence under
 * concurrent writers. Needs Docker; skipped where there is none (CI runs it).
 */
@Tag("docker")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles({"dev", "test"})
// 容器停止前释放测试上下文，避免后台任务继续访问已关闭的数据库。
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PostgresIntegrationTest {
    // 数据目录放内存，避免机械盘拖慢初始化。容器仍按次新建并销毁。
    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:17-alpine")
                    .withTmpFs(Map.of("/var/lib/postgresql/data", "rw"));

    @Autowired SessionEventStore events;

    @Test
    void concurrentWritersGetGaplessSequenceNumbers() throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<SessionEvent>> futures =
                    java.util.stream.IntStream.range(0, 40)
                            .mapToObj(i ->
                                    pool.submit(
                                            () -> events.append("s-pg", "probe", Map.of("i", i))))
                            .toList();
            for (Future<SessionEvent> f : futures) {
                f.get();
            }
        }
        List<Long> seqs = events.after("s-pg", 0).stream().map(SessionEvent::seq).toList();
        assertThat(seqs).hasSize(40);
        assertThat(seqs.get(0)).isEqualTo(1L);
        assertThat(seqs.get(39)).isEqualTo(40L);
    }

    @Test
    void upgradeBackfillsDashboardVersions() {
        DashboardVersionMigrationTest.verify(
                new DriverManagerDataSource(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()),
                "upgrade_check");
    }
}

package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 在真实驱动上复跑反馈、纠正、审批与回滚，覆盖时间参数绑定和证据有效期。 */
@Tag("docker")
@Testcontainers(disabledWithoutDocker = true)
// 容器停止前释放测试上下文，避免后台任务继续访问已关闭的数据库。
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PostgresLearningTest extends LearningApiTest {
    // 数据目录放内存，避免机械盘拖慢初始化。容器仍按次新建并销毁。
    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:17-alpine")
                    .withTmpFs(Map.of("/var/lib/postgresql/data", "rw"));

    @BeforeEach
    void verifyDatabase() {
        assertThat(jdbc.sql("SELECT version()").query(String.class).single())
                .startsWith("PostgreSQL");
    }
}

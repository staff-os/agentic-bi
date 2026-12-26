package io.staffos.app;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * 每类使用独立元数据库，完整启动所有组件。用完立即关闭连接池和后台任务，
 * 不让这些仅用一次的环境挤占共享测试环境的缓存。
 */
@SpringBootTest(properties = "spring.datasource.hikari.minimum-idle=1")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
abstract class IsolatedApiTestSupport extends ApiTestSupport {}

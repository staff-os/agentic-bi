package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TestResult;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 定期测试数据库类数据源的连接，让列表中的状态保持有效。首次失败后下一轮立即复查，连续两次失败才通知数据管理员，避免瞬时抖动造成打扰。 文件和外部快照保存在平台内，不参与巡检。 */
@Component
public class ConnectionChecks {
    private static final int PARALLEL = 4;
    private static final int NOTIFY_AT = 2;
    private static final Logger LOG = LoggerFactory.getLogger(ConnectionChecks.class);

    private final JdbcClient jdbc;
    private final DataSourceService sources;
    private final SourceAlerts alerts;
    private final Clock clock;
    private final Duration every;

    public ConnectionChecks(
            JdbcClient jdbc,
            DataSourceService sources,
            SourceAlerts alerts,
            Clock clock,
            @Value("${bi.datasource.check-interval:PT15M}") Duration every) {
        if (every.isNegative()) {
            throw new IllegalArgumentException("bi.datasource.check-interval 不能为负数");
        }
        this.jdbc = jdbc;
        this.sources = sources;
        this.alerts = alerts;
        this.clock = clock;
        this.every = every;
    }

    private record Source(String tenant, String key, int failures) {}

    private record Health(int failures, Instant since) {}

    /** 检查到期的数据源，返回实际检查的数量。周期为 0 时关闭。 */
    public int tick() {
        if (every.isZero()) {
            return 0;
        }
        Instant now = clock.instant();
        var due = new ArrayList<DataSourceRecord>();
        for (Source s : candidates()) {
            try {
                var source = sources.get(s.tenant(), s.key());
                TestResult last = source.lastTest();
                boolean recheck = s.failures() > 0 && s.failures() < NOTIFY_AT;
                if (last == null || recheck || !last.testedAt().plus(every).isAfter(now)) {
                    due.add(source);
                }
            } catch (BiException ex) {
                LOG.debug("数据源 {} 在检查前已删除", s.key());
            }
        }
        try (var pool = Executors.newFixedThreadPool(PARALLEL, Thread.ofVirtual().factory())) {
            List<Future<?>> running = new ArrayList<>();
            due.forEach(source -> running.add(pool.submit(() -> check(source))));
            for (var task : running) {
                task.get();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException ex) {
            LOG.warn("连接巡检异常", ex.getCause());
        }
        return due.size();
    }

    private List<Source> candidates() {
        return jdbc.sql(
                        "SELECT d.tenant,d.ds_key,COALESCE(h.failures,0) AS failures FROM"
                            + " data_source d LEFT JOIN data_source_health h ON h.ds_key=d.ds_key"
                            + " WHERE d.type<>? ORDER BY d.ds_key")
                .param(DataSourceType.FILE.name())
                .query((rs, i) -> new Source(rs.getString(1), rs.getString(2), rs.getInt(3)))
                .list();
    }

    private void check(DataSourceRecord source) {
        try {
            TestResult result = sources.test(source.tenant(), source.key());
            if (sources.get(source.tenant(), source.key()).version() != source.version()) {
                // 测试期间连接信息被修改，结果可能属于旧配置，按新配置重测一次
                result = sources.test(source.tenant(), source.key());
            }
            if (result.ok()) {
                jdbc.sql("DELETE FROM data_source_health WHERE ds_key=?")
                        .param(source.key())
                        .update();
                return;
            }
            Health health = failed(source.key());
            LOG.warn("数据源 {} 连接检查失败 {} 次，分类 {}", source.key(), health.failures(), result.kind());
            // 重复调用由消息去重键拦截，因此不要求恰好在第二次发送
            if (health.failures() >= NOTIFY_AT) {
                alerts.unreachable(source, result.title(), result.hint(), health.since());
            }
        } catch (BiException ex) {
            LOG.warn("数据源 {} 未完成连接检查：{}", source.key(), ex.code());
        } catch (RuntimeException ex) {
            LOG.warn("数据源 {} 未完成连接检查，错误类型 {}", source.key(), ex.getClass().getSimpleName());
        }
    }

    private Health failed(String key) {
        int n =
                jdbc.sql("UPDATE data_source_health SET failures=failures+1 WHERE ds_key=?")
                        .param(key)
                        .update();
        if (n == 0) {
            Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
            jdbc.sql("INSERT INTO data_source_health(ds_key,failures,failing_since) VALUES(?,1,?)")
                    .params(key, Timestamp.from(now))
                    .update();
            return new Health(1, now);
        }
        return jdbc.sql("SELECT failures,failing_since FROM data_source_health WHERE ds_key=?")
                .param(key)
                .query((rs, i) -> new Health(rs.getInt(1), rs.getTimestamp(2).toInstant()))
                .single();
    }
}

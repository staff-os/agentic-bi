package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties.Source;
import io.staffos.app.store.ExternalSnapshots.PullException;
import io.staffos.app.store.ExternalSnapshots.Reason;
import io.staffos.app.store.SnapshotRuns.Run;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.freshness.FreshnessService;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 外部快照的手动与定时刷新。定时刷新以来源配置中的租户和固定的系统身份执行，只处理该租户已经导入的快照。 失败时原快照不变，结果写入数据源详情，每轮连续失败只通知数据管理员一次。 */
@Component
public class SnapshotRefresh {
    /** 定时刷新的执行身份，不对应任何登录用户，也没有角色和数据权限。 */
    static final String SYSTEM_USER = "snapshot-refresh";

    /** 小于任务锁的最长持有时间。超时后剩余来源留到下一轮。 */
    private static final Duration BUDGET = Duration.ofMinutes(20);

    private static final Logger LOG = LoggerFactory.getLogger(SnapshotRefresh.class);

    private final ExternalSnapshots snapshots;
    private final FileSources files;
    private final SnapshotRuns runs;
    private final DataSourceService sources;
    private final SemanticRepository semantics;
    private final FreshnessService freshness;
    private final SnapshotAlerts alerts;
    private final JdbcAuditSink audit;
    private final Clock clock;

    public SnapshotRefresh(
            ExternalSnapshots snapshots,
            FileSources files,
            SnapshotRuns runs,
            DataSourceService sources,
            SemanticRepository semantics,
            FreshnessService freshness,
            SnapshotAlerts alerts,
            JdbcAuditSink audit,
            Clock clock) {
        this.snapshots = snapshots;
        this.files = files;
        this.runs = runs;
        this.sources = sources;
        this.semantics = semantics;
        this.freshness = freshness;
        this.alerts = alerts;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * 数据源详情中的刷新状态。
     *
     * @param everySeconds 定时刷新周期，0 表示未开启
     * @param nextAt 下次到期时间，未开启时为空
     * @param lastAt 最近一次刷新的时间，升级前导入且尚未刷新时为空
     * @param ok 最近一次刷新成功
     * @param automatic 最近一次由定时任务触发
     * @param message 失败原因，成功时为空
     * @param failures 连续失败次数
     * @param lastSuccessAt 最近一次成功的时间
     * @param merge 增量合并的进度，未设置增量合并或尚未合并时为空
     */
    public record RefreshView(
            long everySeconds,
            @Nullable Instant nextAt,
            @Nullable Instant lastAt,
            boolean ok,
            boolean automatic,
            @Nullable String message,
            int failures,
            @Nullable Instant lastSuccessAt,
            @Nullable MergeView merge) {}

    /**
     * 增量合并的进度。
     *
     * @param rows 当前行数
     * @param changed 最近一次成功刷新时新增、更新和删除的行数
     * @param fullAt 最近一次全量核对的时间
     * @param nextFullAt 此后的首次刷新会再次全量核对
     * @param corrected 最近一次全量核对修正的行数，即增量没有取到的删除和修改
     */
    public record MergeView(
            int rows, int changed, Instant fullAt, Instant nextFullAt, int corrected) {}

    private @Nullable MergeView merge(String tenant, String key) {
        var merge = snapshots.find(tenant, key).map(Source::merge).orElse(null);
        var state = merge == null ? null : snapshots.progress(key).orElse(null);
        return state == null
                ? null
                : new MergeView(
                        state.rows(),
                        state.changed(),
                        state.fullAt(),
                        state.fullAt().plus(merge.full()),
                        state.corrected());
    }

    public RefreshView view(String tenant, DataSourceRecord source) {
        Duration every =
                snapshots.scheduled().stream()
                        .filter(s -> tenant.equals(s.tenant()) && source.key().equals(s.key()))
                        .map(Source::refresh)
                        .findFirst()
                        .orElse(null);
        Run run = runs.find(source.key()).orElse(null);
        Instant last = run == null ? source.updatedAt() : run.attemptedAt();
        Instant next = every == null ? null : last.plus(every);
        long seconds = every == null ? 0 : Math.max(1, every.toSeconds());
        if (run == null) {
            return new RefreshView(
                    seconds, next, null, false, false, null, 0, null, merge(tenant, source.key()));
        }
        Reason reason = run.reason();
        return new RefreshView(
                seconds,
                next,
                run.attemptedAt(),
                reason == null,
                run.automatic(),
                reason == null ? null : reason.text(),
                run.failures(),
                run.succeededAt(),
                merge(tenant, source.key()));
    }

    /** 管理员手动导入（版本为 0）或刷新。失败直接返回给操作人，同时更新详情中的结果。 */
    public DataSourceRecord pull(Scope scope, String key, long version, boolean full) {
        try {
            var record = snapshots.pull(sources, scope, key, version, full);
            succeeded(record, version, false);
            return record;
        } catch (PullException ex) {
            if (files.connectors(scope.tenant()).containsKey(key)) {
                runs.save(key, Run.failed(runs.find(key).orElse(null), now(), false, ex.reason()));
            }
            throw ex;
        }
    }

    private record Due(Source source, DataSourceType connector, @Nullable Run seen, Instant at) {}

    /** 刷新已到期的快照，返回实际执行的数量。 */
    public int tick() {
        Instant started = clock.instant();
        int ran = 0;
        for (Due due : due(started)) {
            if (Duration.between(started, clock.instant()).compareTo(BUDGET) > 0) {
                break;
            }
            try {
                // 等待期间可能已被手动刷新或由其他实例处理
                if (Objects.equals(runs.find(due.source().key()).orElse(null), due.seen())
                        && refresh(due)) {
                    ran++;
                }
            } catch (RuntimeException ex) {
                LOG.warn(
                        "外部快照 {} 的刷新结果未能保存，错误类型 {}",
                        due.source().key(),
                        ex.getClass().getSimpleName());
            }
        }
        return ran;
    }

    private List<Due> due(Instant now) {
        var imported = new HashMap<String, Map<String, DataSourceType>>();
        var result = new ArrayList<Due>();
        for (Source s : snapshots.scheduled()) {
            var connector = imported.computeIfAbsent(s.tenant(), files::connectors).get(s.key());
            if (connector == null) {
                continue;
            }
            Run run = runs.find(s.key()).orElse(null);
            Instant last =
                    run == null ? sources.get(s.tenant(), s.key()).updatedAt() : run.attemptedAt();
            Instant at = last.plus(s.refresh());
            if (!at.isAfter(now)) {
                result.add(new Due(s, connector, run, at));
            }
        }
        result.sort(Comparator.comparing(Due::at));
        return result;
    }

    /** 返回 false 表示本轮跳过：并发已满、数据源刚被他人更新或删除，下一轮重新判断。 */
    private boolean refresh(Due due) {
        Source s = due.source();
        var scope = new Scope(s.tenant(), "", SYSTEM_USER, Set.of(), Map.of(), 0);
        var source = sources.get(s.tenant(), s.key());
        long start = System.nanoTime();
        String outcome = "ok";
        try {
            if (due.connector() != s.type()) {
                throw new PullException(Reason.CONFIG, Reason.CONFIG.text());
            }
            var record = snapshots.pull(sources, scope, s.key(), source.version(), false);
            succeeded(record, source.version(), true);
        } catch (PullException ex) {
            outcome = ex.code().name();
            failed(source, due.seen(), ex.reason());
        } catch (BiException ex) {
            return false;
        } catch (RuntimeException ex) {
            outcome = "INTERNAL";
            LOG.warn("外部快照 {} 保存失败，错误类型 {}", s.key(), ex.getClass().getSimpleName());
            failed(source, due.seen(), Reason.INTERNAL);
        }
        audit.record(
                new AuditRecord(
                        clock.instant(),
                        s.tenant(),
                        SYSTEM_USER,
                        "datasource.snapshot",
                        s.key(),
                        outcome,
                        (System.nanoTime() - start) / 1_000_000));
        return true;
    }

    private void succeeded(DataSourceRecord record, long before, boolean automatic) {
        runs.save(record.key(), Run.succeeded(now(), automatic));
        if (record.version() == before) {
            return;
        }
        // 写入时已推进查询缓存版本，这里让依赖它的数据集立即重新探测最新日期
        for (var dataset : semantics.current().datasets()) {
            if (!dataset.dataSource().equals(record.key())) {
                continue;
            }
            try {
                freshness.updated(dataset);
            } catch (RuntimeException ex) {
                LOG.warn("数据集 {} 未能更新新鲜度，错误类型 {}", dataset.key(), ex.getClass().getSimpleName());
            }
        }
    }

    private void failed(DataSourceRecord source, @Nullable Run previous, Reason reason) {
        Run run = Run.failed(previous, now(), true, reason);
        runs.save(source.key(), run);
        LOG.warn("外部快照 {} 定时刷新失败，保留原数据，原因 {}", source.key(), reason);
        alerts.failed(source, run, reason);
    }

    /** 与数据库时间戳精度一致，读回后可直接比较。 */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}

package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.semantic.model.BusinessEvent;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.LogicalView;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.RowPolicy;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UserMemory;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticRepository;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** 使用元数据库发布完整快照。每个实例独立检查版本，避免只刷新抢到锁的节点。 */
public class SharedSemantics implements SemanticRepository {
    private record Snapshot(
            long version,
            Collection<Domain> domains,
            Collection<DataSource> dataSources,
            Collection<PhysicalTable> tables,
            Collection<Metric> metrics,
            Collection<MetricCaliber> calibers,
            Collection<Dimension> dimensions,
            Collection<Dataset> datasets,
            Collection<VerifiedQuery> verifiedQueries,
            Collection<BusinessEvent> events,
            Collection<UserMemory> userMemories,
            Collection<RowPolicy> rowPolicies,
            @Nullable Collection<OntologyAsset> ontologyAssets,
            @Nullable Collection<LogicalView> logicalViews,
            @Nullable Map<String, String> owners) {
        static Snapshot of(SemanticModel model) {
            return new Snapshot(
                    model.version(),
                    model.domains(),
                    model.dataSources(),
                    model.tables(),
                    model.metrics(),
                    model.calibers(),
                    model.dimensions(),
                    model.datasets(),
                    model.verifiedQueries(),
                    model.events(),
                    model.userMemories(),
                    model.rowPolicies(),
                    model.ontologyAssets(),
                    model.logicalViews(),
                    model.owners());
        }

        SemanticModel model() {
            return SemanticModel.builder()
                    .version(version)
                    .domains(domains)
                    .dataSources(dataSources)
                    .tables(tables)
                    .metrics(metrics)
                    .calibers(calibers)
                    .dimensions(dimensions)
                    .datasets(datasets)
                    .verifiedQueries(verifiedQueries)
                    .events(events)
                    .userMemories(userMemories)
                    .rowPolicies(rowPolicies)
                    .ontologyAssets(ontologyAssets == null ? java.util.List.of() : ontologyAssets)
                    .logicalViews(logicalViews == null ? java.util.List.of() : logicalViews)
                    .owners(owners == null ? Map.of() : owners)
                    .build();
        }
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private volatile SemanticModel current;
    private final SemanticModel base;
    private final String editor;
    private final ReentrantLock lock = new ReentrantLock();
    private final ThreadLocal<Pending> txPending = new ThreadLocal<>();
    private long revision;
    private boolean ready;

    private record Pending(long revision, SemanticModel model) {}

    /** 省略共用对象的维护方时，各租户的数据管理员都可以修改。 */
    public SharedSemantics(SemanticModel base, JdbcClient jdbc, JsonMapper json) {
        this(base, jdbc, json, "");
    }

    public SharedSemantics(SemanticModel base, JdbcClient jdbc, JsonMapper json, String editor) {
        this.current = new InMemorySemanticRepository(base).current();
        this.base = base;
        this.jdbc = jdbc;
        this.json = json;
        this.editor = editor;
    }

    @Override
    public boolean mayEditShared(String tenant) {
        return editor.isBlank() || editor.equals(tenant);
    }

    @Override
    public SemanticModel current(io.staffos.common.Scope scope) {
        var file = QuestionFiles.active(scope);
        return file == null ? forTenant(scope.tenant()) : file;
    }

    @Override
    public SemanticModel current() {
        Pending pending = txPending.get();
        return pending != null ? pending.model() : current;
    }

    /** 同时读取广播版本和对应模型，保留明确由部署配置共享的基础目录。 */
    public View view() {
        lock.lock();
        try {
            Pending pending = txPending.get();
            if (pending != null) {
                return new View(pending.revision(), pending.model(), base);
            }
            return new View(revision, current, base);
        } finally {
            lock.unlock();
        }
    }

    public record View(long revision, SemanticModel model, SemanticModel base) {
        /** 同一版本中该租户可以知道的部分。 */
        public View forTenant(String tenant) {
            return new View(revision, model.forTenant(tenant), base);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(30)
    public void start() {
        lock.lock();
        try {
            ready = true;
            refreshLocked();
        } finally {
            lock.unlock();
        }
    }

    @Scheduled(fixedDelayString = "${bi.semantic.poll:PT2S}")
    public void refresh() {
        lock.lock();
        try {
            refreshLocked();
        } finally {
            lock.unlock();
        }
    }

    private void refreshLocked() {
        if (!ready) {
            return;
        }
        var changed =
                jdbc.sql("SELECT revision,payload FROM semantic_snapshot WHERE id=1 AND revision>?")
                        .param(revision)
                        .query((r, i) ->
                                new Versioned(
                                        r.getLong(1),
                                        json.readValue(r.getString(2), Snapshot.class)))
                        .optional();
        if (changed.isPresent()) {
            Versioned row = changed.get();
            var stored = new InMemorySemanticRepository(row.snapshot().model()).current();
            current =
                    row.snapshot().owners() == null
                            ? new SemanticOwners(jdbc, json).assign(stored, base)
                            : stored;
            revision = row.revision();
        }
    }

    private record Versioned(long revision, Snapshot snapshot) {}

    /** 元数据与快照同时提交，版本冲突时回滚删除，提交后才切换本机快照。 */
    void deleteFile(
            String key,
            org.springframework.transaction.support.TransactionTemplate tx,
            Runnable remove) {
        lock.lock();
        try {
            refreshLocked();
            var next =
                    new InMemorySemanticRepository(current)
                            .update(b -> b.removeUnusedDataSource(key));
            if (next.dataSource(key).isPresent()) {
                throw new BiException(ErrorCode.CONFLICT, "文件数据源仍被语义模型引用");
            }
            long expected = revision;
            tx.executeWithoutResult(status -> {
                remove.run();
                publish(next, expected);
            });
            revision = expected + 1;
            current = next;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public SemanticModel update(UnaryOperator<SemanticModel.Builder> change) {
        lock.lock();
        try {
            Pending pending = txPending.get();
            if (ready && pending == null) {
                refreshLocked();
            }
            SemanticModel startModel = pending != null ? pending.model() : current;
            long expected = pending != null ? pending.revision() : revision;
            // 启动时先回放本地配置、数据集和口径，完成前不广播中间模型。
            var next = new InMemorySemanticRepository(startModel).update(change);
            if (!ready) {
                current = next;
                return next;
            }
            publish(next, expected);
            long nextRev = expected + 1;
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                boolean firstInTx = pending == null;
                txPending.set(new Pending(nextRev, next));
                if (firstInTx) {
                    TransactionSynchronizationManager.registerSynchronization(
                            new TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    Pending committed = txPending.get();
                                    if (committed != null) {
                                        lock.lock();
                                        try {
                                            if (committed.revision() > revision) {
                                                revision = committed.revision();
                                                current = committed.model();
                                            }
                                        } finally {
                                            lock.unlock();
                                        }
                                    }
                                }

                                @Override
                                public void afterCompletion(int status) {
                                    txPending.remove();
                                }
                            });
                }
            } else {
                revision = nextRev;
                current = next;
            }
            return next;
        } finally {
            lock.unlock();
        }
    }

    private void publish(SemanticModel next, long expectedRevision) {
        int n =
                jdbc.sql(
                                "UPDATE semantic_snapshot SET revision=revision+1,payload=? WHERE"
                                        + " id=1 AND revision=?")
                        .params(json.writeValueAsString(Snapshot.of(next)), expectedRevision)
                        .update();
        if (n != 1) {
            refreshLocked();
            throw new BiException(ErrorCode.CONFLICT, "其他实例已发布新版本，请刷新后重试");
        }
    }
}

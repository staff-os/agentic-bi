package io.staffos.app.intelligence;

import io.staffos.app.store.SharedSemantics;
import io.staffos.common.Hashing;
import io.staffos.semantic.graph.DependencyEdge;
import io.staffos.semantic.graph.GraphRef;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每个租户以独立租约构建新批次。任何失败均保留旧指针，读取时另行核对摘要。 */
@Component
public class GraphSyncJob {
    private static final System.Logger LOG = System.getLogger(GraphSyncJob.class.getName());
    private final GraphIndex index;
    private final GraphProjector projector;
    private final SharedSemantics semantics;
    private final JdbcClient db;
    private final String mode;
    private final List<String> tenants;
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean ready;

    public GraphSyncJob(
            GraphIndex index,
            GraphProjector projector,
            SharedSemantics semantics,
            JdbcClient db,
            @Value("${BI_GRAPH_MODE:legacy}") String mode,
            @Value("${BI_GRAPH_TENANTS:t1}") String tenants) {
        this.index = index;
        this.projector = projector;
        this.semantics = semantics;
        this.db = db;
        this.mode = mode;
        this.tenants =
                Arrays.stream(tenants.split(","))
                        .map(String::strip)
                        .filter(s -> !s.isBlank() && !"*".equals(s))
                        .distinct()
                        .toList();
    }

    public record ImpactStatus(
            String mode,
            boolean configured,
            boolean active,
            long modelVersion,
            int edges,
            int unresolved,
            long checkedAt,
            int failures) {}

    private record Batch(String ns, String digest, ImpactStatus status) {}

    record Read(String engine, String reason, Map<GraphRef, List<DependencyEdge>> incoming) {}

    private String mode(String tenant) {
        return tenants.contains(tenant) && List.of("impact", "shadow", "assist").contains(mode)
                ? mode
                : "legacy";
    }

    private Batch batch(String tenant) {
        return db.sql("SELECT * FROM bi_graph_build WHERE tenant=?")
                .param(tenant)
                .query((r, i) ->
                        new Batch(
                                r.getString("active_ns"),
                                r.getString("digest"),
                                new ImpactStatus(
                                        mode(tenant),
                                        index.configured(),
                                        r.getString("active_ns") != null
                                                && r.getString("digest") != null,
                                        r.getLong("model_version"),
                                        r.getInt("edges"),
                                        r.getInt("unresolved"),
                                        r.getLong("checked_at"),
                                        r.getInt("failures"))))
                .optional()
                .orElse(
                        new Batch(
                                null,
                                null,
                                new ImpactStatus(
                                        mode(tenant), index.configured(), false, 0, 0, 0, 0, 0)));
    }

    public ImpactStatus status(String tenant) {
        return batch(tenant).status();
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(50)
    public void start() {
        ready = true;
        tick();
    }

    @Scheduled(fixedDelayString = "${bi.graph.poll:PT15S}")
    public void tick() {
        if (!ready
                || !index.configured()
                || mode.equals("legacy")
                || !busy.compareAndSet(false, true)) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                for (String tenant : tenants) {
                    try {
                        sync(tenant);
                    } catch (RuntimeException ex) {
                        LOG.log(
                                System.Logger.Level.WARNING,
                                "图谱同步失败，将在下个周期重试，错误类型 {0}",
                                ex.getClass().getSimpleName());
                    }
                }
            } finally {
                busy.set(false);
            }
        });
    }

    void sync(String tenant) {
        if (mode(tenant).equals("legacy")) {
            return;
        }
        long now = System.currentTimeMillis();
        String worker = UUID.randomUUID().toString();
        if (db.sql("SELECT count(*) FROM bi_graph_build WHERE tenant=?")
                        .param(tenant)
                        .query(Integer.class)
                        .single()
                == 0) {
            try {
                db.sql("INSERT INTO bi_graph_build(tenant) VALUES(?)").param(tenant).update();
            } catch (DuplicateKeyException ex) {
                return;
            }
        }
        if (db.sql(
                                "UPDATE bi_graph_build SET worker=?,lease_until=? WHERE tenant=?"
                                        + " AND lease_until<?")
                        .params(worker, now + 120000, tenant, now)
                        .update()
                != 1) {
            return;
        }
        try {
            var view = semantics.view();
            var g = projector.project(tenant, view);
            Batch current = batch(tenant);
            String ns = current.ns();
            if (!g.digest.equals(current.digest())) {
                ns = Hashing.sha256(tenant + "|" + worker);
                db.sql("INSERT INTO bi_graph_batch(ns,tenant,created_at) VALUES(?,?,?)")
                        .params(ns, tenant, now)
                        .update();
                var remote = new Neo4jGraphReader(index, ns);
                remote.write(g);
                if (!g.incoming.isEmpty()) {
                    var root = g.incoming.keySet().stream().sorted().findFirst().orElseThrow();
                    remote.read(g, Set.of(root));
                }
                if (!projector.project(tenant, semantics.view()).digest.equals(g.digest)) {
                    return;
                }
            } else if (now - current.status().checkedAt() > 300000) {
                new Neo4jGraphReader(index, ns).verify(g);
            } else {
                cleanup(tenant, now);
                return;
            }
            if (semantics.view().revision() != view.revision()) {
                return;
            }
            db.sql(
                            """
                            UPDATE bi_graph_build SET previous_ns=CASE WHEN active_ns=? THEN previous_ns ELSE active_ns END,
                            active_ns=?,digest=?,model_version=?,edges=?,unresolved=?,checked_at=?
                            WHERE tenant=? AND worker=? AND lease_until>?
                            """)
                    .params(
                            ns,
                            ns,
                            g.digest,
                            g.model.version(),
                            g.edges.size(),
                            g.unresolved.size(),
                            System.currentTimeMillis(),
                            tenant,
                            worker,
                            System.currentTimeMillis())
                    .update();
        } catch (RuntimeException ex) {
            db.sql(
                            "UPDATE bi_graph_build SET failures=failures+1,digest=NULL WHERE"
                                    + " tenant=? AND worker=?")
                    .params(tenant, worker)
                    .update();
            throw ex;
        } finally {
            db.sql(
                            "UPDATE bi_graph_build SET worker=NULL,lease_until=0 WHERE tenant=? AND"
                                    + " worker=?")
                    .params(tenant, worker)
                    .update();
        }
    }

    private void cleanup(String tenant, long now) {
        var expired =
                db.sql(
                                """
                                SELECT b.ns FROM bi_graph_batch b JOIN bi_graph_build a ON b.tenant=a.tenant
                                WHERE a.tenant=? AND b.created_at<? AND b.ns<>a.active_ns AND (a.previous_ns IS NULL OR b.ns<>a.previous_ns)
                                ORDER BY b.created_at LIMIT 2
                                """)
                        .params(tenant, now - 3600000)
                        .query(String.class)
                        .list();
        for (String ns : expired) {
            new Neo4jGraphReader(index, ns).drop();
            db.sql("DELETE FROM bi_graph_batch WHERE tenant=? AND ns=?")
                    .params(tenant, ns)
                    .update();
        }
    }

    Read read(String tenant, ImpactGraph graph, Set<GraphRef> roots) {
        var modeNow = mode(tenant);
        String reason = "";
        if (modeNow.equals("impact") || modeNow.equals("assist")) {
            Batch b = batch(tenant);
            if (!index.configured()) {
                reason = "未配置图服务";
            } else if (!graph.digest.equals(b.digest())) {
                reason = "图谱尚未同步到当前版本";
            } else {
                try {
                    return new Read(
                            "neo4j", "", new Neo4jGraphReader(index, b.ns()).read(graph, roots));
                } catch (RuntimeException ex) {
                    db.sql(
                                    "UPDATE bi_graph_build SET digest=NULL,failures=failures+1"
                                            + " WHERE tenant=? AND active_ns=?")
                            .params(tenant, b.ns())
                            .update();
                    reason = "图服务超时或关系不完整";
                }
            }
        }
        return new Read("local", reason, GraphReader.LOCAL.read(graph, roots));
    }
}

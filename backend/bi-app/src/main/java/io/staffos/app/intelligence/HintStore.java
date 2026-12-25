package io.staffos.app.intelligence;

import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.semantic.model.Hint;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 提案以代号乐观更新，回放和正式版本只追加。快照内不包含查询结果、权限或模型凭据。 */
@Repository
public class HintStore {
    public record Concept(
            String id,
            String name,
            String metric,
            String caliber,
            String domain,
            Hint.Measure measure,
            String definition,
            String source,
            List<String> phrases,
            List<String> positive,
            List<String> negative,
            boolean enabled,
            Hint.@Nullable Topic topic) {
        Hint hint(String tenant) {
            return new Hint(
                    tenant,
                    domain,
                    metric,
                    measure,
                    phrases,
                    new Hint.EvidenceRef(source, caliber, definition),
                    topic);
        }
    }

    public record Book(List<Concept> concepts) {
        public Book {
            concepts = List.copyOf(concepts);
        }

        public List<Hint> hints(String tenant) {
            return concepts.stream().filter(Concept::enabled).map(c -> c.hint(tenant)).toList();
        }
    }

    public record Release(
            long version,
            long parent,
            String proposal,
            String title,
            String author,
            String reviewer,
            Instant createdAt,
            Book book) {
        static Release initial() {
            return new Release(0, 0, "", "初始版本", "", "", Instant.EPOCH, new Book(List.of()));
        }
    }

    public enum State {
        DRAFT,
        BLOCKED,
        READY,
        REJECTED,
        PUBLISHED
    }

    public record Proposal(
            String id,
            long generation,
            long base,
            String title,
            String author,
            Instant updatedAt,
            String change,
            Long restoreFrom,
            Book candidate,
            State state,
            String runId,
            String reviewer,
            String comment) {
        Proposal next(State status, String run, String actor, String note, Instant at) {
            return new Proposal(
                    id,
                    generation + 1,
                    base,
                    title,
                    author,
                    at,
                    change,
                    restoreFrom,
                    candidate,
                    status,
                    run,
                    actor,
                    note);
        }
    }

    public record Outcome(boolean pass, String reason) {}

    public record Sample(
            String metric,
            String question,
            boolean positive,
            boolean required,
            Outcome before,
            Outcome after) {}

    public record HintReplay(
            String id,
            String proposal,
            String by,
            Instant at,
            long revision,
            long permissions,
            String digest,
            int before,
            int after,
            int regressions,
            boolean passed,
            List<Sample> samples) {
        HintReplay requireGain() {
            return new HintReplay(
                    id,
                    proposal,
                    by,
                    at,
                    revision,
                    permissions,
                    digest,
                    before,
                    after,
                    regressions,
                    passed && after > before && regressions == 0,
                    samples);
        }
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final SharedSemantics semantics;

    public HintStore(
            JdbcClient jdbc, TransactionTemplate tx, JsonMapper json, SharedSemantics semantics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
        this.semantics = semantics;
    }

    public List<Hint> current(String tenant) {
        var view = semantics.view();
        return jdbc.sql(
                        """
                        SELECT r.payload FROM hint_release r JOIN semantic_snapshot s ON s.id=1
                        WHERE r.tenant=? AND s.revision=? ORDER BY r.revision DESC LIMIT 1
                        """)
                .params(tenant, view.revision())
                .query(String.class)
                .optional()
                .map(s -> json.readValue(s, Release.class).book().hints(tenant))
                .orElse(List.of());
    }

    Release head(String tenant) {
        return jdbc.sql(
                        "SELECT payload FROM hint_release WHERE tenant=? ORDER BY revision DESC"
                                + " LIMIT 1")
                .param(tenant)
                .query(String.class)
                .optional()
                .map(s -> json.readValue(s, Release.class))
                .orElseGet(Release::initial);
    }

    Release release(String tenant, long version) {
        if (version == 0) {
            return Release.initial();
        }
        return jdbc.sql("SELECT payload FROM hint_release WHERE tenant=? AND revision=?")
                .params(tenant, version)
                .query(String.class)
                .optional()
                .map(s -> json.readValue(s, Release.class))
                .orElseThrow(HintStore::missing);
    }

    List<Release> history(String tenant) {
        return jdbc
                .sql(
                        "SELECT payload FROM hint_release WHERE tenant=? ORDER BY revision DESC"
                                + " LIMIT 30")
                .param(tenant)
                .query(String.class)
                .list()
                .stream()
                .map(s -> json.readValue(s, Release.class))
                .toList();
    }

    List<Proposal> proposals(String tenant) {
        return jdbc
                .sql(
                        "SELECT payload FROM hint_proposal WHERE tenant=? AND state<>'PUBLISHED'"
                                + " ORDER BY updated_at DESC, id DESC LIMIT 60")
                .param(tenant)
                .query(String.class)
                .list()
                .stream()
                .map(s -> json.readValue(s, Proposal.class))
                .toList();
    }

    Proposal get(String tenant, String id) {
        return jdbc.sql("SELECT payload FROM hint_proposal WHERE tenant=? AND id=?")
                .params(tenant, id)
                .query(String.class)
                .optional()
                .map(s -> json.readValue(s, Proposal.class))
                .orElseThrow(HintStore::missing);
    }

    Proposal create(String tenant, Proposal proposal) {
        try {
            jdbc.sql(
                            "INSERT INTO"
                                + " hint_proposal(tenant,id,generation,state,updated_at,payload)"
                                + " VALUES(?,?,?,?,?,?)")
                    .params(
                            tenant,
                            proposal.id(),
                            proposal.generation(),
                            proposal.state().name(),
                            Timestamp.from(proposal.updatedAt()),
                            json.writeValueAsString(proposal))
                    .update();
            return proposal;
        } catch (DuplicateKeyException e) {
            var prior = get(tenant, proposal.id());
            if (prior.author().equals(proposal.author())
                    && prior.base() == proposal.base()
                    && prior.candidate().equals(proposal.candidate())
                    && java.util.Objects.equals(prior.restoreFrom(), proposal.restoreFrom())) {
                return prior;
            }
            throw conflict();
        }
    }

    Proposal save(String tenant, Proposal next) {
        int count =
                jdbc.sql(
                                "UPDATE hint_proposal SET"
                                    + " generation=?,state=?,updated_at=?,payload=? WHERE tenant=?"
                                    + " AND id=? AND generation=?")
                        .params(
                                next.generation(),
                                next.state().name(),
                                Timestamp.from(next.updatedAt()),
                                json.writeValueAsString(next),
                                tenant,
                                next.id(),
                                next.generation() - 1)
                        .update();
        if (count != 1) {
            throw conflict();
        }
        return next;
    }

    HintReplay replay(String tenant, String id) {
        return jdbc.sql("SELECT payload FROM hint_replay WHERE tenant=? AND id=?")
                .params(tenant, id)
                .query(String.class)
                .optional()
                .map(s -> json.readValue(s, HintReplay.class))
                .orElseThrow(HintStore::missing);
    }

    boolean learned(String tenant, String proposal) {
        return jdbc.sql("SELECT COUNT(*) FROM learning_batch WHERE tenant=? AND proposal=?")
                        .params(tenant, proposal)
                        .query(Long.class)
                        .single()
                > 0;
    }

    long policy(String tenant) {
        return jdbc.sql("SELECT revision FROM perm_revision WHERE tenant=?")
                .param(tenant)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    /** 锁只覆盖元数据短事务，试编译已经结束。 */
    private void check(String tenant, Proposal p, HintReplay run) {
        long revision =
                jdbc.sql("SELECT revision FROM semantic_snapshot WHERE id=1 FOR UPDATE")
                        .query(Long.class)
                        .single();
        if (head(tenant).version() != p.base()
                || revision != run.revision()
                || policy(tenant) != run.permissions()) {
            throw conflict();
        }
    }

    void record(String tenant, Proposal next, HintReplay run) {
        tx.executeWithoutResult(status -> {
            check(tenant, next, run);
            GapLedger.check(jdbc, tenant, next, run, false);
            save(tenant, next);
            jdbc.sql("INSERT INTO hint_replay(tenant,id,proposal,payload) VALUES(?,?,?,?)")
                    .params(tenant, run.id(), next.id(), json.writeValueAsString(run))
                    .update();
        });
    }

    void publish(String tenant, Proposal next, HintReplay run, Release release) {
        try {
            tx.executeWithoutResult(status -> {
                check(tenant, next, run);
                GapLedger.check(jdbc, tenant, next, run, true);
                save(tenant, next);
                jdbc.sql(
                                "INSERT INTO hint_release(tenant,revision,proposal,payload)"
                                        + " VALUES(?,?,?,?)")
                        .params(
                                tenant,
                                release.version(),
                                next.id(),
                                json.writeValueAsString(release))
                        .update();
            });
        } catch (DuplicateKeyException e) {
            throw conflict();
        }
    }

    static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "提案、词义版本、权限或语义目录已变化，请刷新并重新回放");
    }

    static BiException missing() {
        return new BiException(ErrorCode.NOT_FOUND, "记录不存在或不可见");
    }
}

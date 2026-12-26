package io.staffos.app.store;

import io.staffos.quality.QualityAssessment;
import io.staffos.quality.QualityAssessment.Evidence;
import io.staffos.quality.QualityPolicy;
import io.staffos.quality.QualityResult;
import io.staffos.quality.QualityRule;
import io.staffos.quality.QualityStore;
import io.staffos.query.result.QueryQuality.Outcome;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Quality rules and results in dataset_quality. */
@Component
public class JdbcQualityStore implements QualityStore, QualityAssessment.History {
    private static final String SELECT =
            "SELECT tenant, dataset, rule_json, result_json, updated_by, updated_at,"
                    + " rule_rev,applied_seq,applied_binding FROM dataset_quality";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    private final TransactionTemplate tx;

    public JdbcQualityStore(JdbcClient jdbc, JsonMapper json, PlatformTransactionManager manager) {
        this.tx = new TransactionTemplate(manager);
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Entry> find(String tenant, String dataset) {
        return jdbc.sql(SELECT + " WHERE tenant = ? AND dataset = ?")
                .params(tenant, dataset)
                .query(this::entry)
                .optional();
    }

    @Override
    public List<Entry> enabled() {
        return jdbc.sql(SELECT + " WHERE enabled = TRUE ORDER BY tenant, dataset")
                .query(this::entry)
                .list();
    }

    @Override
    public List<Entry> list(String tenant) {
        return jdbc.sql(SELECT + " WHERE tenant = ? ORDER BY dataset")
                .param(tenant)
                .query(this::entry)
                .list();
    }

    @Override
    public Entry save(Entry e) {
        try {
            return Objects.requireNonNull(tx.execute(status -> replace(e)));
        } catch (DuplicateKeyException concurrent) {
            // 两个节点首次配置同一数据集，唯一约束失败后在新事务重新读版本。
            return Objects.requireNonNull(tx.execute(status -> replace(e)));
        }
    }

    private Entry replace(Entry e) {
        Object[] values = {
            e.rule().enabled(), json.writeValueAsString(e.rule()), e.updatedBy(),
            Timestamp.from(e.updatedAt()), e.tenant(), e.dataset()
        };
        int n =
                jdbc.sql(
                                """
                                UPDATE dataset_quality SET enabled=?,rule_json=?,result_json=NULL,updated_by=?,updated_at=?,
                                    rule_rev=rule_rev+1,applied_seq=0,applied_binding=NULL
                                WHERE tenant=? AND dataset=?
                                """)
                        .params(values)
                        .update();
        if (n == 0) {
            jdbc.sql(
                            """
                            INSERT INTO dataset_quality(enabled,rule_json,updated_by,updated_at,tenant,dataset,rule_rev)
                            VALUES(?,?,?,?,?,?,1)
                            """)
                    .params(values)
                    .update();
        }
        return find(e.tenant(), e.dataset()).orElseThrow();
    }

    @Override
    @Transactional
    public Optional<Run> begin(
            Entry e,
            String binding,
            boolean dated,
            @Nullable LocalDate day,
            @Nullable Instant notified,
            Instant start) {
        int updated =
                jdbc.sql(
                                """
                                UPDATE dataset_quality SET next_seq=next_seq+1 WHERE tenant=? AND dataset=? AND rule_rev=?
                                """)
                        .params(e.tenant(), e.dataset(), e.ruleRev())
                        .update();
        if (updated == 0) {
            return Optional.empty();
        }
        long seq =
                jdbc.sql("SELECT next_seq FROM dataset_quality WHERE tenant=? AND dataset=?")
                        .params(e.tenant(), e.dataset())
                        .query(Long.class)
                        .single();
        jdbc.sql(
                        """
                        INSERT INTO quality_run (tenant,dataset,seq,rule_rev,binding_rev,scope_kind,business_day,
                           started_at,source_epoch,outcome,reason)
                        VALUES (?,?,?,?,?,?,?,?,?,'UNKNOWN','RUNNING')
                        """)
                .params(
                        e.tenant(),
                        e.dataset(),
                        seq,
                        e.ruleRev(),
                        binding,
                        dated ? "DAY" : "TABLE",
                        day,
                        Timestamp.from(start),
                        notified == null ? null : Timestamp.from(notified))
                .update();
        return Optional.of(new Run(e, seq, binding, dated, day, notified, start));
    }

    @Override
    @Transactional
    public boolean finish(Run run, QualityResult result, boolean current) {
        Entry e = run.entry();
        Entry latest =
                jdbc.sql(SELECT + " WHERE tenant=? AND dataset=? FOR UPDATE")
                        .params(e.tenant(), e.dataset())
                        .query(this::entry)
                        .optional()
                        .orElse(null);
        if (latest == null) {
            return false;
        }
        boolean apply =
                current && latest.ruleRev() == e.ruleRev() && latest.appliedSeq() < run.seq();
        String reason = !apply ? "STALE" : (result.error() == null ? "COMPLETED" : "CHECK_ERROR");
        var policy =
                jdbc.sql(
                                "SELECT rev,mode,severity_json FROM quality_policy WHERE tenant=?"
                                        + " AND dataset=?")
                        .params(e.tenant(), e.dataset())
                        .query((rs, n) -> QualityPolicies.decode(rs, json))
                        .optional()
                        .orElse(QualityPolicy.DEFAULT);
        var unresolved = QualityPolicy.unresolved(openChecks(run), result);
        int done =
                jdbc.sql(
                                """
                                UPDATE quality_run SET applied=?,outcome=?,reason=?,checked_at=?,unresolved=?,policy_rev=?
                                WHERE tenant=? AND dataset=? AND seq=? AND rule_rev=? AND checked_at IS NULL
                                """)
                        .params(
                                apply,
                                result.outcome(e.rule()).name(),
                                reason,
                                Timestamp.from(result.checkedAt()),
                                json.writeValueAsString(unresolved),
                                policy.rev(),
                                e.tenant(),
                                e.dataset(),
                                run.seq(),
                                e.ruleRev())
                        .update();
        if (!apply || done == 0) {
            return false;
        }
        // 锁内对比上一次已提交结果，避免并发复查重复通知或抹掉上次失败。
        jdbc.sql(
                        """
                        UPDATE dataset_quality SET applied_seq=?,applied_binding=?,result_json=? WHERE tenant=? AND dataset=?
                        """)
                .params(
                        run.seq(),
                        run.binding(),
                        json.writeValueAsString(result.after(latest.result())),
                        e.tenant(),
                        e.dataset())
                .update();
        var prior = latest.result();
        List<String> previous = prior == null ? List.of() : prior.failing();
        return result.error() == null && !previous.containsAll(result.failing());
    }

    private Set<String> openChecks(Run run) {
        var e = run.entry();
        return jdbc.sql(
                        """
                        SELECT unresolved FROM quality_run WHERE tenant=? AND dataset=? AND rule_rev=? AND binding_rev=?
                         AND applied=TRUE AND seq<? AND (business_day=? OR (business_day IS NULL AND ?=TRUE))
                         ORDER BY seq DESC LIMIT 1
                        """)
                .params(
                        e.tenant(),
                        e.dataset(),
                        e.ruleRev(),
                        run.binding(),
                        run.seq(),
                        run.day(),
                        run.day() == null)
                .query((rs, n) -> openChecks(rs.getString("unresolved")))
                .optional()
                .orElse(Set.of());
    }

    private Set<String> openChecks(@Nullable String raw) {
        return raw == null
                ? Set.of()
                : Set.copyOf(java.util.Arrays.asList(json.readValue(raw, String[].class)));
    }

    @Override
    public void maintain(Instant now) {
        jdbc.sql(
                        """
                        UPDATE quality_run SET checked_at=?,reason='ABANDONED'
                        WHERE checked_at IS NULL AND started_at<?
                        """)
                .params(Timestamp.from(now), Timestamp.from(now.minus(Duration.ofMinutes(10))))
                .update();
        jdbc.sql("DELETE FROM quality_run WHERE started_at<?")
                .param(Timestamp.from(now.minus(QualityAssessment.RETENTION)))
                .update();
    }

    @Override
    public List<Evidence> read(
            String tenant, List<String> datasets, String source, Instant cutoff) {
        // 每个业务日只读当前规则的最后一条已提交检查。无检查的启用规则也保留，区别于未配置。
        return jdbc.sql(
                        """
                        SELECT dataset,business_day,binding_rev,scope_kind,outcome,reason,notified_at,source_epoch,source_version,rev,mode,severity_json,unresolved,enabled,seq,rule_rev
                        FROM (
                          SELECT q.dataset,r.business_day,r.binding_rev,r.scope_kind,r.outcome,r.reason,p.rev,p.mode,p.severity_json,r.unresolved,q.enabled,r.seq,q.rule_rev,
                            f.notified_at,r.source_epoch,COALESCE(v.version,0) AS source_version,
                            ROW_NUMBER() OVER(PARTITION BY q.dataset,r.business_day ORDER BY r.seq DESC) AS rn
                          FROM dataset_quality q LEFT JOIN quality_policy p ON p.tenant=q.tenant AND p.dataset=q.dataset
                          LEFT JOIN quality_run r ON q.tenant=r.tenant AND q.dataset=r.dataset AND q.rule_rev=r.rule_rev
                               AND r.applied=TRUE AND r.started_at>=:cutoff
                          LEFT JOIN dataset_freshness f ON f.dataset=q.dataset
                          LEFT JOIN data_version v ON v.data_source=:source
                          WHERE q.tenant=:tenant AND q.dataset IN (:datasets) AND (q.enabled=TRUE OR p.mode<>'NOTICE')
                        ) checks WHERE rn=1
                        """)
                .param("tenant", tenant)
                .param("datasets", datasets)
                .param("source", source)
                .param("cutoff", Timestamp.from(cutoff))
                .query((rs, n) ->
                        new Evidence(
                                rs.getString("dataset"),
                                rs.getString("binding_rev"),
                                rs.getObject("business_day", LocalDate.class),
                                "TABLE".equals(rs.getString("scope_kind")),
                                rs.getString("outcome") == null
                                        ? Outcome.UNKNOWN
                                        : Outcome.valueOf(rs.getString("outcome")),
                                rs.getString("reason"),
                                Objects.equals(
                                        rs.getTimestamp("source_epoch"),
                                        rs.getTimestamp("notified_at")),
                                rs.getLong("source_version"),
                                QualityPolicies.decode(rs, json),
                                openChecks(rs.getString("unresolved")),
                                rs.getBoolean("enabled"),
                                rs.getLong("seq"),
                                rs.getLong("rule_rev")))
                .list();
    }

    private Entry entry(ResultSet rs, int row) throws SQLException {
        String result = rs.getString("result_json");
        return new Entry(
                rs.getString("tenant"),
                rs.getString("dataset"),
                json.readValue(rs.getString("rule_json"), QualityRule.class),
                rs.getString("updated_by"),
                rs.getTimestamp("updated_at").toInstant(),
                result == null ? null : json.readValue(result, QualityResult.class),
                rs.getLong("rule_rev"),
                rs.getLong("applied_seq"),
                rs.getString("applied_binding"));
    }
}

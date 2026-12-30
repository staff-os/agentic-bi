package io.staffos.app.intelligence;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.app.intelligence.HintStore.HintReplay;
import io.staffos.app.intelligence.HintStore.Proposal;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Hint;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 只在同租户内合并相同问法。未经用户显式提交的词面仅用于计算分组摘要。 */
@Component
public class GapLedger {
    private static final Vocabulary LEXICON = Vocabulary.of("governance");

    private static final Pattern PREFIX =
            Pattern.compile(
                    LEXICON.expand("^(?:(?:{{gap.prefix}}|近[0-9]{1,3}天|过去[0-9]{1,3}天)的?)+"));
    private static final String OPEN =
            " FROM learning_signal WHERE tenant=? AND applied_in IS NULL AND happened_at>=?";
    private final JdbcClient jdbc;
    private final Clock clock;

    public GapLedger(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    record Signal(
            long id,
            String topic,
            String session,
            long seq,
            String origin,
            String reason,
            String phrase,
            String metric,
            String caliber) {}

    record Batch(String proposal, long through, String digest, long base) {}

    private static String topic(String tenant, String words) {
        String text = Hint.normalize(words).replaceAll("[\\s?？。！!，,]+", "");
        return Hashing.sha256(tenant + "|" + PREFIX.matcher(text).replaceFirst(""));
    }

    public void observe(SessionEvent event) {
        if (!EventType.CLARIFICATION.equals(event.type())
                && !EventType.ERROR.equals(event.type())) {
            return;
        }
        String origin = "CLARIFY";
        String reason = Objects.toString(event.payload().get("kind"), "other");
        if (EventType.ERROR.equals(event.type())) {
            origin = "ERROR";
            reason =
                    switch (Objects.toString(event.payload().get("code"), "")) {
                        case "PERMISSION_DENIED", "UNAUTHORIZED" -> "permission";
                        case "UNKNOWN_FIELD", "INVALID_QUERY" -> "missing";
                        case "INCOMPATIBLE_GRAIN" -> "grain";
                        default -> "execution";
                    };
        } else if (!List.of("append", "replace", "value").contains(reason)) {
            reason = "other";
        }
        var tenant =
                jdbc.sql("SELECT tenant FROM chat_session WHERE id=?")
                        .param(event.sessionId())
                        .query(String.class)
                        .optional();
        if (tenant.isEmpty()) {
            return;
        }
        String words = Objects.toString(event.payload().get("original"), reason);
        insert(tenant.get(), event.sessionId(), event.seq(), origin, words, reason, "", "", "");
    }

    private void insert(
            String tenant,
            String session,
            long seq,
            String origin,
            String question,
            String reason,
            String phrase,
            String metric,
            String caliber) {
        jdbc.sql(
                        """
                        INSERT INTO learning_signal(tenant,session_id,seq,origin,topic,reason,phrase,metric,caliber,happened_at)
                        VALUES(?,?,?,?,?,?,?,?,?,?)
                        """)
                .params(
                        tenant,
                        session,
                        seq,
                        origin,
                        topic(tenant, question),
                        reason,
                        phrase,
                        metric,
                        caliber,
                        Timestamp.from(clock.instant()))
                .update();
    }

    /** 改评或撤回差评时撤销关联的待审纠正，不能让旧证据继续计票。 */
    public void rated(AnswerFeedback f) {
        if (!"down".equals(f.rating()) || !"metric".equals(f.reason())) {
            remove(f.tenant(), f.sessionId(), f.seq(), "CORRECTION");
        }
        if ("down".equals(f.rating())
                && jdbc.sql(
                                "SELECT reason FROM learning_signal WHERE tenant=? AND session_id=?"
                                        + " AND seq=? AND origin='RATING'")
                        .params(f.tenant(), f.sessionId(), f.seq())
                        .query(String.class)
                        .optional()
                        .filter(Objects.toString(f.reason(), "other")::equals)
                        .isPresent()) {
            return;
        }
        remove(f.tenant(), f.sessionId(), f.seq(), "RATING");
        if ("down".equals(f.rating())) {
            insert(
                    f.tenant(),
                    f.sessionId(),
                    f.seq(),
                    "RATING",
                    f.question(),
                    Objects.toString(f.reason(), "other"),
                    "",
                    "",
                    "");
        }
    }

    private void remove(String tenant, String session, long seq, String origin) {
        jdbc.sql(
                        "DELETE FROM learning_signal WHERE tenant=? AND session_id=? AND seq=? AND"
                                + " origin=?")
                .params(tenant, session, seq, origin)
                .update();
    }

    @Transactional
    public void correct(
            Scope scope,
            String session,
            long seq,
            String question,
            String phrase,
            String metric,
            String caliber) {
        var old =
                jdbc.sql(
                                "SELECT phrase,metric,caliber FROM learning_signal WHERE tenant=?"
                                        + " AND session_id=? AND seq=? AND origin='CORRECTION' FOR"
                                        + " UPDATE")
                        .params(scope.tenant(), session, seq)
                        .query((rs, n) ->
                                List.of(rs.getString(1), rs.getString(2), rs.getString(3)))
                        .optional();
        if (old.isPresent() && old.get().equals(List.of(phrase, metric, caliber))) {
            return;
        }
        remove(scope.tenant(), session, seq, "CORRECTION");
        insert(
                scope.tenant(),
                session,
                seq,
                "CORRECTION",
                question,
                "metric",
                phrase,
                metric,
                caliber);
    }

    @Transactional
    public void withdraw(Scope scope, String session, long seq) {
        remove(scope.tenant(), session, seq, "CORRECTION");
    }

    private static List<Signal> rows(JdbcClient.StatementSpec sql) {
        return sql.query((r, n) ->
                        new Signal(
                                r.getLong("event_id"),
                                r.getString("topic"),
                                r.getString("session_id"),
                                r.getLong("seq"),
                                r.getString("origin"),
                                r.getString("reason"),
                                r.getString("phrase"),
                                r.getString("metric"),
                                r.getString("caliber")))
                .list();
    }

    private static Timestamp since(Instant at) {
        return Timestamp.from(at.truncatedTo(ChronoUnit.DAYS).minus(90, ChronoUnit.DAYS));
    }

    /** 回放批次只保留摘要。过期的短语与会话引用按天清理，已发布内容由版本治理独立保存。 */
    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "PT24H",
            initialDelayString = "PT10M")
    public void purge() {
        jdbc.sql("DELETE FROM learning_signal WHERE happened_at<?")
                .param(since(clock.instant()))
                .update();
    }

    List<Signal> recent(String tenant) {
        return rows(
                jdbc.sql("SELECT *" + OPEN + " ORDER BY event_id DESC LIMIT 5001")
                        .params(tenant, since(clock.instant())));
    }

    static String digest(List<Signal> events) {
        return Hashing.sha256(events.stream().map(Signal::id).sorted().toList().toString());
    }

    List<Batch> batches(String tenant, String topic) {
        return jdbc.sql(
                        "SELECT proposal,upper_id,digest,parent_version FROM learning_batch WHERE"
                                + " tenant=? AND topic=? ORDER BY upper_id DESC")
                .params(tenant, topic)
                .query((r, n) ->
                        new Batch(r.getString(1), r.getLong(2), r.getString(3), r.getLong(4)))
                .list();
    }

    void freeze(String tenant, Proposal p, String topic, List<Signal> events) {
        long upper = events.stream().mapToLong(Signal::id).max().orElseThrow();
        jdbc.sql(
                        "INSERT INTO"
                            + " learning_batch(tenant,proposal,topic,upper_id,digest,parent_version)"
                            + " VALUES(?,?,?,?,?,?)")
                .params(tenant, p.id(), topic, upper, digest(events), p.base())
                .update();
    }

    /** 在 P1 的短事务中检查冻结成员；删除、改评或撤回会使原批次失效。 */
    static void check(JdbcClient jdbc, String tenant, Proposal p, HintReplay run, boolean publish) {
        var batch =
                jdbc.sql(
                                "SELECT topic,upper_id,digest FROM learning_batch WHERE tenant=?"
                                        + " AND proposal=?")
                        .params(tenant, p.id())
                        .query((r, n) -> new Frozen(r.getString(1), r.getLong(2), r.getString(3)))
                        .optional();
        if (batch.isEmpty()) {
            return;
        }
        var b = batch.get();
        var all =
                rows(
                        jdbc.sql("SELECT *" + OPEN + " AND topic=? ORDER BY event_id FOR UPDATE")
                                .params(tenant, since(run.at()), b.topic()));
        var frozen = all.stream().filter(e -> e.id() <= b.upper()).toList();
        if (!digest(frozen).equals(b.digest())) {
            throw HintStore.conflict();
        }
        var target =
                p.candidate().concepts().stream()
                        .filter(c -> c.id().equals(p.change()))
                        .findFirst()
                        .orElseThrow(HintStore::conflict);
        if (!target.enabled()
                || all.stream()
                        .filter(e -> e.origin().equals("CORRECTION"))
                        .anyMatch(e ->
                                !e.metric().equals(target.metric())
                                        || !e.caliber().equals(target.caliber())
                                        || !target.phrases().contains(e.phrase()))) {
            throw HintStore.conflict();
        }
        // 其他问法也可能对同一个短语给出相反纠正。不能用分组边界绕过冲突校验。
        var term =
                frozen.stream()
                        .filter(e -> e.origin().equals("CORRECTION"))
                        .findFirst()
                        .orElseThrow(HintStore::conflict);
        var conflicts =
                jdbc.sql(
                                "SELECT COUNT(*)"
                                        + OPEN
                                        + " AND phrase=? AND origin='CORRECTION' AND (metric<>? OR"
                                        + " caliber<>?)")
                        .params(
                                tenant,
                                since(run.at()),
                                term.phrase(),
                                target.metric(),
                                target.caliber())
                        .query(Long.class)
                        .single();
        if (conflicts != 0) {
            throw HintStore.conflict();
        }
        if (publish) {
            if (run.after() <= run.before() || run.regressions() != 0) {
                throw HintStore.conflict();
            }
            int count =
                    jdbc.sql(
                                    "UPDATE learning_signal SET applied_in=? WHERE tenant=? AND"
                                        + " topic=? AND applied_in IS NULL AND happened_at>=? AND"
                                        + " event_id<=?")
                            .params(p.id(), tenant, b.topic(), since(run.at()), b.upper())
                            .update();
            if (count != frozen.size()) {
                throw HintStore.conflict();
            }
        }
    }

    private record Frozen(String topic, long upper, String digest) {}
}

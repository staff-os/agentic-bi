package io.staffos.app.intelligence;

import io.staffos.app.intelligence.AutomationAdmissions.Capability;
import io.staffos.app.intelligence.AutomationAdmissions.Condition;
import io.staffos.app.intelligence.AutomationAdmissions.EvaluationKind;
import io.staffos.app.intelligence.AutomationAdmissions.Recent;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 自动化能力是否达到启用条件。只统计数量，不读取问句、数据集名称和结论。 */
@Component
class AutomationEvidence {
    /** 正确率要证明不低于这个值。 */
    static final double FLOOR = 0.95;

    static final int DAYS = 14;
    static final double FALSE_ALARMS = 0.05;
    static final double REJECTED = 0.2;

    /** 最近这么多次里有这么多次被否定就退回。 */
    static final int WINDOW = 50;

    static final int LIMIT = 3;

    private static final String ACCURACY = "单侧 95% 下界不低于 95%（59 次零错误或 93 次 1 个错误）";
    private static final String NONE = "还没有记录";

    private final JdbcClient db;
    private final Clock clock;

    AutomationEvidence(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /** 观察到的次数，以及其中不对的次数。 */
    private record Tally(int total, int failed) {}

    /**
     * 各项条件的当前值。
     *
     * @param verified 上次标记需要重新验证的时间，之前的成绩不算
     * @param observed 本轮观察开始的时间，之前的使用记录不算
     */
    List<Condition> conditions(
            String tenant, Capability capability, Instant verified, Instant observed) {
        return switch (capability) {
            case DATASET_CHOICE -> {
                var blind = evaluation(tenant, EvaluationKind.DATASET_BLIND, verified);
                yield List.of(
                        accuracy(
                                "blind",
                                "真实盲测：自动选用准确率",
                                blind.map(e -> new Tally(e.total(), e.failed())).orElse(null),
                                "还没有导入盲测成绩"),
                        none(
                                "wrong",
                                "真实盲测：自动选用后的错误执行",
                                blind.map(e -> new Tally(e.total(), e.wrong())).orElse(null)),
                        accuracy(
                                "agreement",
                                "影子判断与用户选择一致",
                                tally(
                                        """
                                        SELECT COUNT(*), SUM(CASE WHEN agreed THEN 0 ELSE 1 END)
                                        FROM dataset_choice_decision WHERE tenant=? AND happened_at>=?
                                        AND mode='SHADOW' AND decision='PICKED' AND agreed IS NOT NULL
                                        """,
                                        tenant,
                                        observed),
                                NONE),
                        days(
                                """
                                SELECT MIN(happened_at) FROM dataset_choice_decision
                                WHERE tenant=? AND happened_at>=? AND mode='SHADOW'
                                """,
                                tenant,
                                observed));
            }
            case ALERT_ANALYSIS ->
                    List.of(
                            none(
                                    "cases",
                                    "已知原因样例的错误归因",
                                    evaluation(tenant, EvaluationKind.ATTRIBUTION_CASES, verified)
                                            .map(e -> new Tally(e.total(), e.failed()))
                                            .orElse(null)),
                            accuracy(
                                    "rating",
                                    "收件人评价结论准确",
                                    tally(
                                            """
                                            SELECT COUNT(*), SUM(CASE WHEN rating='INACCURATE' THEN 1 ELSE 0 END)
                                            FROM alert_analysis WHERE tenant=? AND created_at>=?
                                            AND rating IS NOT NULL
                                            """,
                                            tenant,
                                            observed),
                                    NONE),
                            share(
                                    "replay",
                                    "真实业务回放的误报率",
                                    FALSE_ALARMS,
                                    evaluation(tenant, EvaluationKind.ALERT_REPLAY, verified)
                                            .map(e -> new Tally(e.total(), e.failed()))
                                            .orElse(null)),
                            share(
                                    "rejected",
                                    "结论未通过审查的比例",
                                    REJECTED,
                                    tally(
                                            """
                                            SELECT COUNT(*), SUM(CASE WHEN verdict='REJECTED' THEN 1 ELSE 0 END)
                                            FROM alert_analysis WHERE tenant=? AND created_at>=?
                                            AND verdict IN ('CONCLUDED','REJECTED')
                                            """,
                                            tenant,
                                            observed)),
                            days(
                                    """
                                    SELECT MIN(created_at) FROM alert_analysis
                                    WHERE tenant=? AND created_at>=? AND verdict IS NOT NULL
                                    """,
                                    tenant,
                                    observed));
        };
    }

    /** 启用之后最近一批使用中被否定的次数。 */
    Recent recent(String tenant, Capability capability, Instant since) {
        String sql =
                switch (capability) {
                    case DATASET_CHOICE ->
                            """
                            SELECT COUNT(*), SUM(CASE WHEN agreed=FALSE THEN 1 ELSE 0 END) FROM (
                              SELECT agreed FROM dataset_choice_decision WHERE tenant=? AND happened_at>=?
                              AND mode='ACTIVE' AND decision='PICKED'
                              ORDER BY happened_at DESC, session_id, seq DESC LIMIT 50) t
                            """;
                    case ALERT_ANALYSIS ->
                            """
                            SELECT COUNT(*), SUM(CASE WHEN rating='INACCURATE' THEN 1 ELSE 0 END) FROM (
                              SELECT rating FROM alert_analysis WHERE tenant=? AND rated_at>=?
                              AND rating IS NOT NULL
                              ORDER BY rated_at DESC, user_id, finding LIMIT 50) t
                            """;
                };
        Tally t = tally(sql, tenant, since);
        return new Recent(t.total(), t.failed(), WINDOW, LIMIT);
    }

    private record Evaluation(int total, int failed, int wrong) {}

    private Optional<Evaluation> evaluation(String tenant, EvaluationKind kind, Instant since) {
        return db.sql(
                        """
                        SELECT total, failed, wrong FROM automation_evaluation
                        WHERE tenant=? AND kind=? AND created_at>=?
                        ORDER BY created_at DESC, reference LIMIT 1
                        """)
                .params(tenant, kind.name(), Timestamp.from(since))
                .query((rs, n) -> new Evaluation(rs.getInt(1), rs.getInt(2), rs.getInt(3)))
                .optional();
    }

    private Tally tally(String sql, String tenant, Instant since) {
        return db.sql(sql)
                .params(tenant, Timestamp.from(since))
                .query((rs, n) -> new Tally(rs.getInt(1), rs.getInt(2)))
                .single();
    }

    private static Condition accuracy(String key, String name, @Nullable Tally t, String missing) {
        if (t == null || t.total() == 0) {
            return new Condition(key, name, ACCURACY, missing, 0, Binomial.needed(0, FLOOR), false);
        }
        int hits = t.total() - t.failed();
        boolean met = Binomial.reaches(t.failed(), t.total(), FLOOR);
        String current = hits + "/" + t.total() + "，下界 " + percent(Binomial.lower(hits, t.total()));
        int more = met ? 0 : Binomial.needed(t.failed(), FLOOR) - t.total();
        return new Condition(key, name, ACCURACY, current, t.total(), more, met);
    }

    private static Condition none(String key, String name, @Nullable Tally t) {
        boolean known = t != null && t.total() > 0;
        return new Condition(
                key,
                name,
                "0 次",
                known ? t.failed() + " 次（共 " + t.total() + " 题）" : "还没有导入成绩",
                known ? t.total() : 0,
                0,
                known && t.failed() == 0);
    }

    private static Condition share(String key, String name, double limit, @Nullable Tally t) {
        boolean known = t != null && t.total() > 0;
        double rate = known ? (double) t.failed() / t.total() : 1;
        return new Condition(
                key,
                name,
                "不高于 " + Math.round(limit * 100) + "%",
                known ? percent(rate) + "（" + t.failed() + "/" + t.total() + "）" : NONE,
                known ? t.total() : 0,
                0,
                known && rate <= limit);
    }

    private Condition days(String sql, String tenant, Instant since) {
        long seen =
                db.sql(sql)
                        .params(tenant, Timestamp.from(since))
                        .query((rs, n) -> Optional.ofNullable(rs.getTimestamp(1)))
                        .single()
                        .map(t -> Duration.between(t.toInstant(), clock.instant()).toDays())
                        .orElse(0L);
        return new Condition(
                "days", "观察时间", "至少 " + DAYS + " 天", seen + " 天", (int) seen, 0, seen >= DAYS);
    }

    /** 下界向下取整，避免 94.96% 显示成 95.0%。 */
    private static String percent(double v) {
        return String.format(Locale.ROOT, "%.1f%%", Math.floor(v * 1000 + 1e-9) / 10);
    }
}

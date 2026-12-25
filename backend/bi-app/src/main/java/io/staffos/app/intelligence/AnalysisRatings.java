package io.staffos.app.intelligence;

import io.staffos.app.intelligence.AutomationAdmissions.Capability;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** 收件人对告警自动分析的评价。只保存评价结果，只有收件人本人可以查看和修改。 */
@Service
public class AnalysisRatings {
    private static final Logger LOG = LoggerFactory.getLogger(AnalysisRatings.class);

    private final JdbcClient db;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    public AnalysisRatings(JdbcClient db, Clock clock, ApplicationEventPublisher events) {
        this.db = db;
        this.clock = clock;
        this.events = events;
    }

    public enum Rating {
        ACCURATE,
        INACCURATE
    }

    public record AnalysisRating(@Nullable Rating rating) {}

    /**
     * 本人收到的一次有结论的分析。
     *
     * @param rating 还没有评价时为空
     */
    public record RatedAnalysis(String finding, @Nullable Rating rating) {}

    /** 本人可以评价的分析，与消息一样保留 90 天。 */
    public List<RatedAnalysis> mine(Scope scope) {
        return db.sql(
                        """
                        SELECT finding, rating FROM alert_analysis
                        WHERE tenant=? AND user_id=? AND verdict='CONCLUDED'
                        ORDER BY created_at DESC, finding
                        """)
                .params(scope.tenant(), scope.userId())
                .query((rs, n) -> {
                    String rating = rs.getString(2);
                    return new RatedAnalysis(
                            rs.getString(1), rating == null ? null : Rating.valueOf(rating));
                })
                .list();
    }

    public AnalysisRating rate(Scope scope, String finding, AnalysisRating given) {
        Rating rating = given.rating();
        if (rating == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择准确或不准确");
        }
        int changed =
                db.sql(
                                """
                                UPDATE alert_analysis SET rating=?, rated_at=?
                                WHERE tenant=? AND user_id=? AND finding=? AND verdict='CONCLUDED'
                                """)
                        .params(
                                rating.name(),
                                Timestamp.from(clock.instant()),
                                scope.tenant(),
                                scope.userId(),
                                finding)
                        .update();
        if (changed == 0) {
            throw new BiException(ErrorCode.NOT_FOUND, "这次自动分析不存在或已过期");
        }
        if (rating == Rating.INACCURATE) {
            try {
                events.publishEvent(
                        new AutomationDisputed(scope.tenant(), Capability.ALERT_ANALYSIS));
            } catch (RuntimeException e) {
                LOG.warn("告警自动归因的退回检查没有完成", e);
            }
        }
        return new AnalysisRating(rating);
    }
}

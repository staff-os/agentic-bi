package io.staffos.query.exec;

import java.sql.Statement;
import java.time.Duration;

/** 仅在实际需要访问仓库时申请资源。排队时间计入超时。 */
@FunctionalInterface
public interface QueryScheduler {
    enum Kind {
        SEMANTIC,
        PAGE,
        SNAPSHOT,
        ALL_ROWS,
        ANALYSIS,
        VALUES,
        SQL,
        RELATION,
        QUALITY
    }

    @FunctionalInterface
    interface Work {
        RowSet execute(Duration remaining, Stop stop);
    }

    /** 将在执行的语句绑定到当前任务，调度端可从另一线程请求取消。 */
    interface Stop {
        void attach(Statement statement);

        boolean cancelled();
    }

    RowSet schedule(String tenant, Kind kind, Duration timeout, Work work);
}

package io.staffos.app.store;

import io.staffos.app.store.ExternalSnapshots.Reason;
import io.staffos.app.store.SnapshotRuns.Run;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.monitor.MessageBody.MessageBlock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/** 外部快照定时刷新失败时，向数据源所属租户的数据管理员发送消息中心通知。 */
@Component
class SnapshotAlerts {
    private final SourceAlerts alerts;

    SnapshotAlerts(SourceAlerts alerts) {
        this.alerts = alerts;
    }

    /** 去重键取本轮失败的开始时间，因此连续失败只产生一条消息，恢复后再次失败会重新通知。 */
    void failed(DataSourceRecord source, Run run, Reason reason) {
        Instant since = run.failingSince();
        Instant success = run.succeededAt();
        alerts.send(
                source,
                "snapshot:" + source.key() + ":" + (since == null ? 0 : since.toEpochMilli()),
                "定时刷新失败",
                List.of(
                        MessageBlock.text(null, "数据源「" + source.name() + "」定时刷新失败，已保留原快照。"),
                        MessageBlock.note("原因", reason.text()),
                        MessageBlock.note(
                                "最近一次成功", success == null ? "暂无记录" : alerts.time(success)),
                        MessageBlock.note("影响", "依赖它的问数、看板、订阅和告警会继续使用旧数据。恢复前不再重复提醒，最新结果见数据源详情。")));
    }
}

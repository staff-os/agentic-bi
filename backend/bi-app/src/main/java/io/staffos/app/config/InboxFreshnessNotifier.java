package io.staffos.app.config;

import io.staffos.app.store.JdbcAuditSink;
import io.staffos.app.store.SourceAlerts;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.freshness.FreshnessNotifier;
import io.staffos.freshness.SyncRun;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.modeling.DatasetRecord;
import io.staffos.modeling.DatasetStore;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.semantic.model.Dataset;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Tells the people who look after a dataset and its data source, in their inboxes, that a sync
 * found the structure the dataset uses gone or changed. Failed scheduled syncs go to the data
 * stewards, and syncs started by hand into the audit log once their outcome is known.
 */
final class InboxFreshnessNotifier implements FreshnessNotifier {
    private final InboxStore inbox;
    private final DataSourceService sources;
    private final DatasetStore datasets;
    private final SourceAlerts alerts;
    private final JdbcAuditSink audit;
    private final Clock clock;

    InboxFreshnessNotifier(
            InboxStore inbox,
            DataSourceService sources,
            DatasetStore datasets,
            SourceAlerts alerts,
            JdbcAuditSink audit,
            Clock clock) {
        this.inbox = inbox;
        this.sources = sources;
        this.datasets = datasets;
        this.alerts = alerts;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public void syncFinished(String tenant, SyncRun run) {
        boolean ok = run.state() == SyncRun.State.OK;
        Instant end = run.finishedAt() == null ? clock.instant() : run.finishedAt();
        if (!run.automatic()) {
            audit.record(
                    new AuditRecord(
                            end,
                            tenant,
                            run.startedBy(),
                            "datasource.sync",
                            run.dataSource(),
                            ok ? "ok" : ErrorCode.INVALID_QUERY.name(),
                            Duration.between(run.startedAt(), end).toMillis()));
        } else if (!ok) {
            Instant since = run.failingSince() == null ? end : run.failingSince();
            alerts.syncFailed(
                    sources.get(tenant, run.dataSource()), String.valueOf(run.message()), since);
        }
    }

    @Override
    public void structureChanged(
            String tenant,
            String dataSource,
            String dataSourceName,
            Dataset dataset,
            List<String> problems) {
        Set<String> people = new LinkedHashSet<>();
        datasets.find(dataset.key())
                .ifPresent((DatasetRecord r) -> {
                    people.add(r.createdBy());
                    people.add(r.updatedBy());
                });
        DataSourceRecord source = sources.get(tenant, dataSource);
        people.add(source.updatedBy());
        people.add(source.createdBy());
        people.removeIf(p -> p.isBlank() || p.equals("system"));
        List<MessageBlock> blocks = new ArrayList<>();
        blocks.add(
                MessageBlock.text(
                        null,
                        "数据源「" + dataSourceName + "」同步后发现，数据集「" + dataset.name() + "」用到的结构有变化："));
        for (String p : problems) {
            blocks.add(MessageBlock.text(null, "· " + p));
        }
        blocks.add(MessageBlock.note("影响", "用到这些字段的问数、看板组件、订阅和告警可能取数失败或结果有误，请检查数据集，必要时调整后重新发布。"));
        MessageBody body =
                new MessageBody(
                        blocks, List.of(new MessageAction("open_dataset", "打开数据集", dataset.key())));
        LocalDate day = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        for (String user : people) {
            inbox.add(
                    new InboxMessage(
                            Ids.newId("msg"),
                            tenant,
                            user,
                            InboxMessage.Kind.SYSTEM,
                            null,
                            "struct:"
                                    + dataset.key()
                                    + ":"
                                    + day
                                    + ":"
                                    + Integer.toHexString(problems.hashCode()),
                            "【系统】数据集「" + dataset.name() + "」受数据源结构变更影响",
                            body,
                            clock.instant(),
                            null));
        }
    }
}

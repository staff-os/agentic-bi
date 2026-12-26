package io.staffos.app.config;

import io.staffos.common.Ids;
import io.staffos.freshness.FreshnessService;
import io.staffos.modeling.DatasetStore;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.quality.QualityAssessment;
import io.staffos.quality.QualityNotifier;
import io.staffos.quality.QualityResult;
import io.staffos.quality.QualityResult.Finding;
import io.staffos.quality.QualityService;
import io.staffos.quality.QualityStore;
import io.staffos.query.QueryService;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Data quality checks and the inbox messages about them. */
@Configuration(proxyBeanMethods = false)
public class QualityConfig {

    @Bean
    QueryService.Metadata queryMetadata(FreshnessService freshness, QualityAssessment quality) {
        return new QueryService.Metadata(freshness, freshness, quality);
    }

    @Bean
    QualityAssessment qualityAssessment(
            QualityAssessment.History history, Clock clock, ZoneId zone) {
        return new QualityAssessment(history, clock, zone);
    }

    @Bean
    QualityService qualityService(
            SemanticRepository semantics,
            FreshnessService freshness,
            QueryExecutor executor,
            QualityStore store,
            InboxStore inbox,
            DatasetStore datasets,
            Clock clock,
            ZoneId zone) {
        return new QualityService(
                semantics,
                freshness,
                executor,
                store,
                notifier(inbox, datasets, clock),
                clock,
                zone);
    }

    /** Tells whoever set the rule and, in the same tenant, whoever looks after the dataset. */
    private static QualityNotifier notifier(InboxStore inbox, DatasetStore datasets, Clock clock) {
        return (entry, dataset, result) -> {
            Set<String> people = new LinkedHashSet<>(List.of(entry.updatedBy()));
            datasets.find(dataset.key())
                    .filter(r -> r.tenant().equals(entry.tenant()))
                    .ifPresent(r -> people.addAll(List.of(r.createdBy(), r.updatedBy())));
            people.removeIf(p -> p.isBlank() || p.equals("system"));
            String title = "【系统】数据集「" + dataset.name() + "」的数据质量检查未通过";
            MessageBody body =
                    new MessageBody(
                            blocks(result),
                            List.of(new MessageAction("open_dataset", "打开数据集", dataset.key())));
            String dedupe =
                    "quality:"
                            + dataset.key()
                            + ":"
                            + result.checkedAt().toEpochMilli()
                            + ":"
                            + Integer.toHexString(result.failing().hashCode());
            for (String user : people) {
                inbox.add(
                        new InboxMessage(
                                Ids.newId("msg"),
                                entry.tenant(),
                                user,
                                InboxMessage.Kind.SYSTEM,
                                null,
                                dedupe,
                                title,
                                body,
                                clock.instant(),
                                null));
            }
        };
    }

    private static List<MessageBlock> blocks(QualityResult result) {
        List<MessageBlock> blocks = new ArrayList<>();
        blocks.add(
                MessageBlock.text(
                        null,
                        result.day() == null
                                ? "检查了整张表，以下项目未通过："
                                : "检查了 " + result.day() + " 的数据，以下项目未通过："));
        for (Finding f : result.findings()) {
            if (f.outcome() == QualityResult.Outcome.FAIL) {
                blocks.add(MessageBlock.text(null, "· " + f.name() + "：" + f.detail()));
            }
        }
        blocks.add(MessageBlock.note("影响", "使用这份数据的问数、看板、告警和报告可能不准确。它们不会因此停止，请尽快核实。恢复前不重复提醒。"));
        return blocks;
    }
}

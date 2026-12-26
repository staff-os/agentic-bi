package io.staffos.quality;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Quality rules and their latest results, by tenant and dataset. */
public interface QualityStore {
    /**
     * A stored rule.
     *
     * @param updatedBy who set it; told when a check fails
     * @param result the latest result; null until the first check after a change
     */
    record Entry(
            String tenant,
            String dataset,
            QualityRule rule,
            String updatedBy,
            Instant updatedAt,
            @Nullable QualityResult result,
            long ruleRev,
            long appliedSeq,
            @Nullable String appliedBinding) {}

    /** 记录检查开始时的绑定。日检查未取得日期时保留未知范围。 */
    record Run(
            Entry entry,
            long seq,
            String binding,
            boolean dated,
            @Nullable LocalDate day,
            @Nullable Instant notifiedAt,
            Instant startedAt) {}

    Optional<Entry> find(String tenant, String dataset);

    /** Enabled rules of every tenant. */
    List<Entry> enabled();

    List<Entry> list(String tenant);

    /** 保存并返回新版本。 */
    Entry save(Entry entry);

    /** 在取数前分配序号，旧版本任务不执行。 */
    Optional<Run> begin(
            Entry entry,
            String binding,
            boolean dated,
            @Nullable LocalDate day,
            @Nullable Instant notifiedAt,
            Instant startedAt);

    /** 只有成功提交且出现新的失败项才需要发通知。 */
    boolean finish(Run run, QualityResult result, boolean current);

    /** 清理过期检查，失去租约的未完成任务不能再提交。 */
    void maintain(Instant now);
}

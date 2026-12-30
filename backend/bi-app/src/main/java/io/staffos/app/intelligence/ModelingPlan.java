package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.modeling.DatabasePlanner.Candidate;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 仅返回建模决策依据和本人的草稿标识，不返回源数据、连接配置或查询结果。 */
public record ModelingPlan(
        String id,
        String dataSource,
        String domain,
        String revision,
        String signature,
        State state,
        boolean probe,
        List<String> goals,
        List<String> references,
        List<String> tables,
        int budgetSeconds,
        int total,
        int completed,
        Instant createdAt,
        String message,
        List<PlanCandidate> candidates,
        List<DraftResult> results) {

    public enum State {
        QUEUED,
        RUNNING,
        READY,
        APPLYING,
        COMPLETED,
        PARTIAL,
        CANCELLED,
        TIMED_OUT,
        FAILED,
        INTERRUPTED,
        STALE;

        boolean busy() {
            return this == QUEUED || this == RUNNING || this == APPLYING;
        }

        boolean resumable() {
            return this == CANCELLED || this == TIMED_OUT || this == INTERRUPTED || this == FAILED;
        }
    }

    public record PlanDomain(String key, String name) {}

    public record PlanCandidate(
            String table,
            String key,
            String name,
            String role,
            String status,
            String grain,
            @Nullable String timeField,
            List<String> metrics,
            List<String> dimensions,
            List<String> relations,
            List<io.staffos.modeling.DatabasePlanner.ProposedTerm> terms,
            List<String> evidence,
            List<String> warnings,
            List<String> goals,
            String signature) {
        static PlanCandidate of(Candidate c) {
            return new PlanCandidate(
                    c.table(),
                    c.key(),
                    c.name(),
                    c.role(),
                    c.status(),
                    c.grain(),
                    c.timeField(),
                    c.metrics(),
                    c.dimensions(),
                    c.relations(),
                    c.terms(),
                    c.evidence(),
                    c.warnings(),
                    c.goals(),
                    c.signature());
        }
    }

    public record PlanReference(String key, String name, String domain) {}

    public record ModelingCatalog(
            String revision,
            boolean truncated,
            List<String> tables,
            List<PlanDomain> domains,
            List<PlanReference> references,
            int maxTables,
            int maxProbes) {}

    public record StartPlan(
            String requestId,
            String dataSource,
            String domain,
            String revision,
            List<String> tables,
            boolean probe,
            List<String> goals,
            List<String> references,
            @Nullable Integer budgetSeconds) {
        public StartPlan {
            if (requestId == null
                    || !requestId.matches("[a-zA-Z0-9_-]{8,80}")
                    || invalidKey(dataSource)
                    || invalidKey(domain)
                    || revision == null
                    || !revision.matches("[a-f0-9]{64}")) {
                throw invalid("请提供请求标识、数据源、业务域和当前目录修订。");
            }
            if (budgetSeconds == null) {
                budgetSeconds = 60;
            }
            if (budgetSeconds < 5 || budgetSeconds > 120) {
                throw invalid("分析预算须为 5 至 120 秒。");
            }
            tables = items(tables, probe ? PlanCatalog.PROBE_LIMIT : PlanCatalog.LIMIT, 512);
            references = items(references, 8, 128);
            goals = items(goals, 8, 80);
        }

        int seconds() {
            return java.util.Objects.requireNonNull(budgetSeconds);
        }

        private static boolean invalidKey(String key) {
            return key == null || key.isBlank() || key.length() > 128;
        }
    }

    public record ApplyPlan(String signature, List<String> keys) {
        public ApplyPlan {
            keys = items(keys, PlanCatalog.LIMIT, 40);
            if (signature == null || signature.isBlank() || keys.isEmpty()) {
                throw invalid("请先确认本次建模方案和需要创建的草稿。");
            }
        }
    }

    public enum ResultState {
        CREATED,
        FAILED
    }

    public record DraftResult(String key, ResultState status, String message) {}

    private static List<String> items(@Nullable List<String> entries, int limit, int length) {
        if (entries == null) {
            return List.of();
        }
        if (entries.size() > limit
                || entries.stream()
                        .anyMatch(s ->
                                s == null
                                        || s.isBlank()
                                        || s.length() > length
                                        || s.chars().anyMatch(Character::isISOControl))) {
            throw invalid("列表内容不合法或超过数量限制，请缩小范围后重试。");
        }
        var normalized = entries.stream().distinct().sorted().toList();
        if (normalized.size() != entries.size()) {
            throw invalid("不能重复选择同一项。");
        }
        return normalized;
    }

    static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    static BiException conflict(String message) {
        return new BiException(ErrorCode.CONFLICT, message);
    }

    static BiException missing() {
        return new BiException(ErrorCode.NOT_FOUND, "找不到可用的建模任务。");
    }
}

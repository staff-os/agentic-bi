package io.staffos.metrics;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.MetricCaliber;
import java.time.Instant;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * A caliber version proposed through metric management. Drafts and versions under review live only
 * here; approved versions are also applied to the semantic layer (and re-applied at startup).
 *
 * @param caliberId {@code metric@vN}
 * @param metric metric key
 * @param version version number
 * @param dataset dataset the caliber computes on; empty for a composite metric
 * @param definition how it computes
 * @param reason why the change is made
 * @param status lifecycle state
 * @param proposedBy who wrote it
 * @param proposedAt when it was first saved
 * @param submittedAt when it was last submitted for review
 * @param reviewedBy who last approved or rejected it
 * @param reviewedAt when
 * @param reviewComment the reviewer's comment; required on rejection
 * @param replay the test run saved when it was submitted
 * @param updatedAt last change, for optimistic updates
 * @param tenant the tenant whose steward proposed it, not part of the API; null for versions from
 *     before this was kept
 * @param replaces 批准时被替换的当前口径，用于还原口径时间线；未批准、首个版本和升级前的版本为空
 */
public record CaliberChange(
        String caliberId,
        String metric,
        int version,
        String dataset,
        Definition definition,
        String reason,
        Status status,
        String proposedBy,
        Instant proposedAt,
        @Nullable Instant submittedAt,
        @Nullable String reviewedBy,
        @Nullable Instant reviewedAt,
        @Nullable String reviewComment,
        @Nullable Replay replay,
        Instant updatedAt,
        @JsonIgnore @Nullable String tenant,
        @JsonIgnore @Nullable String replaces) {

    /** Lifecycle of a proposed version. A rejected version goes back to draft with the comment. */
    public enum Status {
        DRAFT,
        REVIEW,
        ACTIVE,
        RETIRED
    }

    /** 评审试编译和批准发布共用同一份口径定义。 */
    MetricCaliber activeFor(String approver) {
        return caliber(CaliberStatus.ACTIVE, approver);
    }

    /** 写入语义层的口径，带生效日期和被替换的版本。重启恢复与批准使用同一方法。 */
    MetricCaliber caliber(CaliberStatus as, @Nullable String approver) {
        return definition
                .toCaliber(metric, version, dataset, reason, as, approver)
                .effective(definition.effectiveFrom(), replaces);
    }

    /**
     * 批准时确定生效日期，并记录被替换的当前口径。没有填写日期时取批准当天。首个版本之前没有别的口径，适用于全部日期，不自动补日期。
     *
     * @param today 批准当天的业务日期
     * @param replaced 批准前的当前口径，首个版本为空
     */
    CaliberChange approvedOn(LocalDate today, @Nullable MetricCaliber replaced) {
        LocalDate from = definition.effectiveFrom();
        if (from != null && from.isAfter(today)) {
            throw DefinitionCheck.invalid(
                    "口径生效日期 " + from + " 还没有到，批准会立即切换当前口径。请撤回后改用计划生效时间，或把口径生效日期改为今天或更早");
        }
        return replaced == null
                ? replacing(null, from)
                : replacing(replaced.id(), from == null ? today : from);
    }

    /** 通知中附带的生效日期说明。 */
    String applies() {
        LocalDate from = definition.effectiveFrom();
        return from == null ? "" : "；口径生效日期 " + from;
    }

    private CaliberChange replacing(@Nullable String current, @Nullable LocalDate from) {
        return new CaliberChange(
                caliberId,
                metric,
                version,
                dataset,
                definition.from(from),
                reason,
                status,
                proposedBy,
                proposedAt,
                submittedAt,
                reviewedBy,
                reviewedAt,
                reviewComment,
                replay,
                updatedAt,
                tenant,
                current);
    }

    /** True while it can still change: a draft or a version under review. */
    public boolean open() {
        return status == Status.DRAFT || status == Status.REVIEW;
    }

    /** A copy with a new definition and reason. */
    public CaliberChange edited(Definition next, String why, Instant at) {
        return new CaliberChange(
                caliberId,
                metric,
                version,
                dataset,
                next,
                why,
                status,
                proposedBy,
                proposedAt,
                submittedAt,
                reviewedBy,
                reviewedAt,
                reviewComment,
                null,
                at,
                tenant,
                replaces);
    }

    /** A copy moved to review with its test run. */
    public CaliberChange submitted(Replay run, Instant at) {
        return new CaliberChange(
                caliberId,
                metric,
                version,
                dataset,
                definition,
                reason,
                Status.REVIEW,
                proposedBy,
                proposedAt,
                at,
                reviewedBy,
                reviewedAt,
                reviewComment,
                run,
                at,
                tenant,
                replaces);
    }

    /** A copy with a new status, as decided by {@code by}. */
    public CaliberChange decided(Status next, String by, @Nullable String comment, Instant at) {
        return new CaliberChange(
                caliberId,
                metric,
                version,
                dataset,
                definition,
                reason,
                next,
                proposedBy,
                proposedAt,
                submittedAt,
                by,
                at,
                comment,
                replay,
                at,
                tenant,
                replaces);
    }

    /** A copy back in draft, keeping who last reviewed it. */
    public CaliberChange withdrawn(Instant at) {
        return new CaliberChange(
                caliberId,
                metric,
                version,
                dataset,
                definition,
                reason,
                Status.DRAFT,
                proposedBy,
                proposedAt,
                submittedAt,
                reviewedBy,
                reviewedAt,
                reviewComment,
                replay,
                at,
                tenant,
                replaces);
    }
}

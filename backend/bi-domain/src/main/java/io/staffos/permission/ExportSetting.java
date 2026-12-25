package io.staffos.permission;

import io.staffos.query.acl.DatasetPolicy.Targets;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 租户的导出权限设置。
 *
 * @param restricted 只允许指定的人导出
 * @param allowed 可以导出的用户和用户组
 * @param version 保存时带回的版本，0 表示还没有设置过
 * @param updatedBy 最后修改人
 * @param updatedAt 最后修改时间
 */
public record ExportSetting(
        boolean restricted,
        Targets allowed,
        long version,
        @Nullable String updatedBy,
        @Nullable Instant updatedAt) {
    /** 没有设置过：能看到数据的人都可以导出。 */
    public static final ExportSetting NONE =
            new ExportSetting(false, Targets.NOBODY, 0, null, null);
}

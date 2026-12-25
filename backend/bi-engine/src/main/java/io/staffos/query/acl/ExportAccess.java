package io.staffos.query.acl;

import io.staffos.common.Copies;
import io.staffos.query.acl.DatasetPolicy.Targets;
import java.util.Map;

/**
 * 一个租户的导出限制。
 *
 * @param restricted 只有指定的人可以导出；关闭时能看到数据的人都可以导出
 * @param allowed 可以导出的用户和用户组，平台管理员始终可以
 * @param levels 限制了导出密级的数据集及允许的最高密级，对所有人生效
 */
public record ExportAccess(boolean restricted, Targets allowed, Map<String, Integer> levels) {
    /** 不限制导出。 */
    public static final ExportAccess OPEN = new ExportAccess(false, Targets.NOBODY, Map.of());

    public ExportAccess {
        allowed = allowed == null ? Targets.NOBODY : allowed;
        levels = Copies.map(levels);
    }
}

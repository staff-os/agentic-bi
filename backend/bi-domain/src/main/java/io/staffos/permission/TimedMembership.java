package io.staffos.permission;

import java.time.Instant;

/**
 * 有期限的用户组成员。每次解析权限时按当前时间判断是否有效，到期后不依赖任何定时任务。
 *
 * @param tenant 租户
 * @param groupId 用户组
 * @param userId 用户
 * @param startsAt 开始时间（含）
 * @param endsAt 到期时间（不含）
 * @param grantedBy 批准人
 */
public record TimedMembership(
        String tenant,
        String groupId,
        String userId,
        Instant startsAt,
        Instant endsAt,
        String grantedBy) {

    /** 此刻是否有效。 */
    public boolean activeAt(Instant now) {
        return !now.isBefore(startsAt) && now.isBefore(endsAt);
    }
}

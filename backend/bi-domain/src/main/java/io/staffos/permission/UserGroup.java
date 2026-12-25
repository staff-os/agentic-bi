package io.staffos.permission;

import io.staffos.common.Copies;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A platform user group and what it grants its members.
 *
 * @param tenant tenant id
 * @param id stable id
 * @param name display name, unique in the tenant
 * @param description what the group is for
 * @param members user ids
 * @param attrs attribute values granted to members, added to their own
 * @param clearance clearance granted to members, or null when the group grants none
 * @param version optimistic lock version
 * @param updatedBy last editor
 * @param updatedAt last edit
 * @param externalGroups 对应的企业用户组名称，单点登录时在其中任一组的人自动成为成员
 */
public record UserGroup(
        String tenant,
        String id,
        String name,
        String description,
        List<String> members,
        Map<String, List<String>> attrs,
        @Nullable Integer clearance,
        long version,
        String updatedBy,
        Instant updatedAt,
        @Nullable String parentId,
        List<String> externalGroups) {

    public UserGroup {
        externalGroups = Copies.list(externalGroups);
        members = Copies.list(members);
        attrs = Copies.map(attrs);
    }
}

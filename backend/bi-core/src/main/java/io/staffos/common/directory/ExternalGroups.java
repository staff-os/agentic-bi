package io.staffos.common.directory;

import java.util.Collection;

/** 企业身份系统中的用户组，每次单点登录时更新。 */
public interface ExternalGroups {

    /** 用这次登录带来的用户组整体替换上次的记录，空集合表示不在任何组里。 */
    void record(String tenant, String userId, Collection<String> names);
}

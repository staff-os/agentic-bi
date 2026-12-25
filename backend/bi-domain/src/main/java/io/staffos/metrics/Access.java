package io.staffos.metrics;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;

/** Who may manage metrics. */
final class Access {
    private Access() {}

    static boolean steward(Scope s) {
        return s.hasRole(Scope.DATA_STEWARD) || s.isAdmin();
    }

    static void requireSteward(Scope s) {
        if (!steward(s)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有数据管理员或平台管理员可以管理指标口径");
        }
    }
}

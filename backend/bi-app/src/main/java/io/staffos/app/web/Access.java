package io.staffos.app.web;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;

/** Role checks for API features beyond plain querying. */
final class Access {
    static final String SQL_EXPLORER = "sql_explorer";

    private Access() {}

    /** SQL text and the SQL gateway are for SQL explorers, data stewards and admins. */
    static boolean canSeeSql(Scope s) {
        return s.isAdmin() || s.hasRole(Scope.DATA_STEWARD) || s.hasRole(SQL_EXPLORER);
    }

    static void requireSql(Scope s) {
        if (!canSeeSql(s)) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED, "SQL access needs the sql_explorer role");
        }
    }

    static void requireSteward(Scope s) {
        if (!s.isAdmin() && !s.hasRole(Scope.DATA_STEWARD)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "Only data stewards can do this");
        }
    }
}

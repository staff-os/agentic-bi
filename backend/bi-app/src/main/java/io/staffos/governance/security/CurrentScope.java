package io.staffos.governance.security;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** The current request's scope. */
public final class CurrentScope {
    private CurrentScope() {}

    public static Scope get() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a instanceof ScopeAuthentication s) {
            return s.scope();
        }
        throw new BiException(ErrorCode.PERMISSION_DENIED, "Not signed in");
    }

    /**
     * The current request's identity as the token carries it, before platform grants. Store this, not
     * {@link #get()}, for work done later on the user's behalf: grants are added again when it runs,
     * so changes to them apply.
     */
    public static Scope identity() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a instanceof ScopeAuthentication s) {
            return s.identity();
        }
        throw new BiException(ErrorCode.PERMISSION_DENIED, "Not signed in");
    }
}

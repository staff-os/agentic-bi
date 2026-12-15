package io.aibi.governance.security;

import io.aibi.common.BiException;
import io.aibi.common.ErrorCode;
import io.aibi.common.Scope;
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
}

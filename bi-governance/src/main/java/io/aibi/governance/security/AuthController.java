package io.aibi.governance.security;

import io.aibi.common.BiException;
import io.aibi.common.ErrorCode;
import io.aibi.common.Scope;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Returns the current authenticated user's profile and effective roles. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

  /**
   * Current signed-in user summary.
   *
   * @param userId stable user identifier
   * @param displayName human-readable name
   * @param email user email, if available
   * @param tenant tenant identifier
   * @param roles effective BI roles
   * @param clearance effective clearance level (0-3)
   * @param authMode authentication source ({@code staffos} or {@code jwt})
   */
  public record Me(
      String userId,
      String displayName,
      @Nullable String email,
      String tenant,
      Set<String> roles,
      int clearance,
      String authMode) {}

  @GetMapping("/me")
  public Me me() {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    if (!(a instanceof ScopeAuthentication auth)) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "Not signed in");
    }
    Scope scope = auth.scope();
    String cred = String.valueOf(auth.getCredentials());
    String mode = cred.startsWith("staffos:") ? "staffos" : "jwt";
    return new Me(
        scope.userId(),
        auth.displayName(),
        auth.email(),
        scope.tenant(),
        scope.roles(),
        scope.clearance(),
        mode);
  }
}

package io.aibi.governance.security;

import io.aibi.common.Scope;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** An authenticated request carrying the user's {@link Scope}. */
public final class ScopeAuthentication extends AbstractAuthenticationToken {
  private static final long serialVersionUID = 1L;
  private final Scope scope;
  private final String token;
  private final String displayName;
  private final @Nullable String email;

  public ScopeAuthentication(Scope scope, Jwt jwt) {
    super(scope.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
    this.scope = scope;
    this.token = jwt.getTokenValue();
    String name = jwt.getClaimAsString("name");
    this.displayName = name == null || name.isBlank() ? scope.userId() : name;
    this.email = jwt.getClaimAsString("email");
    setAuthenticated(true);
  }

  public Scope scope() {
    return scope;
  }

  /** The user's name from the token, or the user id when it carries none. */
  public String displayName() {
    return displayName;
  }

  /** The user's e-mail from the token, if any. */
  public @Nullable String email() {
    return email;
  }

  @Override
  public Object getCredentials() {
    return token;
  }

  @Override
  public Object getPrincipal() {
    return scope.userId();
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof ScopeAuthentication other && other.scope.equals(scope) && super.equals(o);
  }

  @Override
  public int hashCode() {
    return List.of(scope, super.hashCode()).hashCode();
  }
}

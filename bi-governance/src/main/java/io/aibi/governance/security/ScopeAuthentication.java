package io.aibi.governance.security;

import io.aibi.common.Scope;
import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** An authenticated request carrying the user's {@link Scope}. */
public final class ScopeAuthentication extends AbstractAuthenticationToken {
  private static final long serialVersionUID = 1L;
  private final Scope scope;
  private final String token;

  public ScopeAuthentication(Scope scope, Jwt jwt) {
    super(scope.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
    this.scope = scope;
    this.token = jwt.getTokenValue();
    setAuthenticated(true);
  }

  public Scope scope() {
    return scope;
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

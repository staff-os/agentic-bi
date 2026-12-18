package io.staffos.governance.security;

import io.staffos.common.Scope;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** An authenticated request carrying the user's {@link Scope}. */
public final class ScopeAuthentication extends AbstractAuthenticationToken {
  private static final long serialVersionUID = 1L;
  private final Scope scope;
  private final Scope identity;
  private final String token;
  private final String displayName;
  private final @Nullable String email;

  /** An authentication whose scope is the token's identity as it is. */
  public ScopeAuthentication(Scope scope, Jwt jwt) {
    this(scope, scope, jwt);
  }

  /**
   * An authentication with the effective scope and the identity it was resolved from.
   *
   * @param scope the effective scope: identity plus platform grants
   * @param identity the identity the token carries
   * @param jwt the token
   */
  public ScopeAuthentication(Scope scope, Scope identity, Jwt jwt) {
    this(
        scope,
        identity,
        jwt.getTokenValue(),
        jwt.getClaimAsString("name"),
        jwt.getClaimAsString("email"));
  }

  /**
   * An authentication built from a non-JWT trusted session (such as StaffOS gateway BFF).
   *
   * @param scope the effective scope: identity plus platform grants
   * @param identity the identity carried by the upstream session
   * @param credential opaque credential identifier
   * @param displayName user display name, or null to fall back to {@code scope.userId()}
   * @param email user email, if any
   */
  public ScopeAuthentication(
      Scope scope,
      Scope identity,
      String credential,
      @Nullable String displayName,
      @Nullable String email) {
    super(scope.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
    this.scope = scope;
    this.identity = identity;
    this.token = credential;
    this.displayName = displayName == null || displayName.isBlank() ? scope.userId() : displayName;
    this.email = email;
    setAuthenticated(true);
  }

  public Scope scope() {
    return scope;
  }

  /** The identity the token carries, before platform grants. */
  public Scope identity() {
    return identity;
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

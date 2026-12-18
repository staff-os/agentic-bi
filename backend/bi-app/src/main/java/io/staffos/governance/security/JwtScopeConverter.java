package io.staffos.governance.security;

import io.staffos.common.Scope;
import io.staffos.common.ScopeResolver;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Builds a {@link Scope} from token claims: {@code sub}, {@code tenant}, {@code workspace}, {@code
 * roles} (list), {@code attrs} (map of attribute to values, used by row policies) and {@code
 * clearance} (0-3). Missing claims give the narrowest scope.
 */
public final class JwtScopeConverter implements Converter<Jwt, AbstractAuthenticationToken> {
  private final ScopeResolver resolver;

  /** A converter that takes the token's identity as it is. */
  public JwtScopeConverter() {
    this(ScopeResolver.IDENTITY);
  }

  /**
   * A converter that adds what the platform grants to the token's identity.
   *
   * @param resolver adds the grants
   */
  public JwtScopeConverter(ScopeResolver resolver) {
    this.resolver = resolver;
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt jwt) {
    Scope identity = scope(jwt);
    return new ScopeAuthentication(resolver.resolve(identity), identity, jwt);
  }

  public static Scope scope(Jwt jwt) {
    Set<String> roles = new LinkedHashSet<>();
    List<String> claimed = jwt.getClaimAsStringList("roles");
    if (claimed != null) {
      roles.addAll(claimed);
    }
    Map<String, List<String>> attrs = new LinkedHashMap<>();
    Map<String, Object> raw = jwt.getClaimAsMap("attrs");
    if (raw != null) {
      raw.forEach((k, v) ->
          attrs.put(
              k,
              v instanceof List<?> l
                  ? l.stream().map(String::valueOf).toList()
                  : List.of(String.valueOf(v))));
    }
    Object clearance = jwt.getClaims().get("clearance");
    int level = clearance instanceof Number n ? n.intValue() : 0;
    return new Scope(
        orDefault(jwt.getClaimAsString("tenant"), "default"),
        orDefault(jwt.getClaimAsString("workspace"), "default"),
        jwt.getSubject(),
        roles,
        attrs,
        Math.max(0, Math.min(3, level)));
  }

  private static String orDefault(String v, String d) {
    return v == null || v.isBlank() ? d : v;
  }
}

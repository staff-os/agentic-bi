package io.staffos.governance.security;

import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Token, local account and gateway session settings.
 *
 * @param jwtSecret HS256 secret, at least 32 bytes; production uses an OIDC issuer or StaffOS BFF
 * @param issuerUri OIDC issuer; when set, tokens are validated against its keys
 * @param staffos StaffOS gateway BFF session settings
 * @param local built-in username/password login settings
 */
@Validated
@ConfigurationProperties("bi.security")
public record SecurityProperties(
    @Size(min = 32) String jwtSecret,
    @Nullable String issuerUri,
    @Nullable Staffos staffos,
    @Nullable Local local) {

  /**
   * Local username/password authentication settings.
   *
   * @param enabled enable {@code POST /api/v1/auth/login} (defaults to {@code true})
   * @param bootstrapPassword initial password used when seeding accounts that do not yet exist
   */
  public record Local(@Nullable Boolean enabled, @Nullable String bootstrapPassword) {
    public boolean isEnabled() {
      return enabled == null || enabled;
    }
  }

  public boolean localAuthEnabled() {
    return local == null || local.isEnabled();
  }

  /**
   * StaffOS gateway BFF session verification settings.
   *
   * @param enabled accept StaffOS gateway sessions when no Bearer token is present
   * @param gatewayUrl internal gateway base URL (e.g. {@code http://platform-gateway:20000})
   * @param productKey manifest product key expected in {@code /auth/me}
   * @param sessionCookie BFF session cookie name (defaults to {@code STAFFOS_SID})
   * @param cacheTtl how long a verified {@code /auth/me} context is cached
   */
  public record Staffos(
      boolean enabled,
      @Nullable String gatewayUrl,
      @Nullable String productKey,
      @Nullable String sessionCookie,
      @Nullable Duration cacheTtl) {

    public String resolvedProductKey() {
      return productKey == null || productKey.isBlank() ? "bi" : productKey.trim();
    }

    public String resolvedSessionCookie() {
      return sessionCookie == null || sessionCookie.isBlank()
          ? "STAFFOS_SID"
          : sessionCookie.trim();
    }

    public Duration resolvedCacheTtl() {
      return cacheTtl == null || cacheTtl.isNegative() ? Duration.ofSeconds(15) : cacheTtl;
    }
  }
}

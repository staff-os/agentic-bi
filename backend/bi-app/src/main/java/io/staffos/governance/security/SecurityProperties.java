package io.staffos.governance.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Token, local account, single sign-on and gateway session settings.
 *
 * @param jwtSecret HS256 secret, at least 32 bytes; signs the sessions the platform issues
 * @param issuerUri OIDC issuer; when set, its tokens are accepted and validated against its keys
 * @param trustedProxies own reverse proxies in front of the platform, each appending to {@code
 *     X-Forwarded-For}; tells sign-in limits which address to believe
 * @param staffos StaffOS gateway BFF session settings
 * @param local built-in username/password login settings
 * @param login limits on failed sign-ins
 * @param oidc browser sign-in through {@code issuerUri}
 */
@Validated
@ConfigurationProperties("bi.security")
public record SecurityProperties(
        @Size(min = 32) String jwtSecret,
        @Nullable String issuerUri,
        @Nullable @Min(0) @Max(10) Integer trustedProxies,
        @Nullable Staffos staffos,
        @Nullable Local local,
        @Nullable @Valid Login login,
        @Nullable Oidc oidc) {

    public SecurityProperties {
        if (jwtSecret != null
                && jwtSecret.strip().toUpperCase(java.util.Locale.ROOT).startsWith("CHANGE_ME")) {
            throw new IllegalArgumentException(
                    "bi.security.jwt-secret must be replaced with a real random secret");
        }
    }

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
     * Limits on failed sign-ins.
     *
     * @param maxFailures failures within the window that lock an account
     * @param sourceFailures failures within the window that lock an address
     * @param window how long failures count, and how long a lock lasts
     */
    public record Login(@Min(1) int maxFailures, @Min(1) int sourceFailures, Duration window) {
        static final Login DEFAULT = new Login(5, 30, Duration.ofMinutes(15));

        public Login {
            if (window == null || window.compareTo(Duration.ofSeconds(1)) < 0) {
                throw new IllegalArgumentException(
                        "bi.security.login.window must be at least one second");
            }
        }
    }

    public Login loginLimits() {
        return login == null ? Login.DEFAULT : login;
    }

    /**
     * Browser sign-in through the OIDC issuer (authorization code with PKCE).
     *
     * @param clientId client registered for the platform; single sign-on is off without it
     * @param clientSecret secret of a confidential client; leave empty for a public one
     * @param scopes scopes to ask for, separated by spaces; {@code openid} is always included
     * @param name provider name on the sign-in button
     * @param defaultTenant tenant of users whose token names none
     * @param groupsClaim ID Token 中列出企业用户组的声明，空表示不同步
     */
    public record Oidc(
            @Nullable String clientId,
            @Nullable String clientSecret,
            @Nullable String scopes,
            @Nullable String name,
            @Nullable String defaultTenant,
            @Nullable String groupsClaim) {

        String resolvedScopes() {
            Set<String> out = new LinkedHashSet<>(List.of("openid"));
            String wanted = scopes == null || scopes.isBlank() ? "profile email" : scopes.trim();
            out.addAll(List.of(wanted.split("\\s+")));
            return String.join(" ", out);
        }

        String resolvedName() {
            return name == null || name.isBlank() ? "单点登录" : name.trim();
        }

        String resolvedTenant() {
            return defaultTenant == null || defaultTenant.isBlank()
                    ? LocalAccountStore.TENANT
                    : defaultTenant.trim();
        }
    }

    public boolean issuerConfigured() {
        return issuerUri != null && !issuerUri.isBlank();
    }

    /** The client for browser sign-in, or null when it is not set up. */
    @Nullable Oidc ssoClient() {
        Oidc client = oidc;
        if (!issuerConfigured() || client == null) {
            return null;
        }
        String id = client.clientId();
        return id == null || id.isBlank() ? null : client;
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

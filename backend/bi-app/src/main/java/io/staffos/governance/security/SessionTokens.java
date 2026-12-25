package io.staffos.governance.security;

import io.staffos.common.Scope;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/** Issues the platform's own session tokens and tells them apart from anyone else's. */
@Component
public class SessionTokens {
    static final String LOCAL = "local";
    static final String OIDC = "oidc";
    private static final String ISSUER = "agentic-bi";
    private static final String SOURCE = "auth";
    private static final String VERSION = "sv";
    private static final Duration TTL = Duration.ofHours(8);

    private final JwtEncoder encoder;

    public SessionTokens(SecurityProperties props) {
        this.encoder = NimbusJwtEncoder.withSecretKey(SecurityConfig.key(props)).build();
    }

    /** A session of a built-in account, valid as long as the account stays as it is. */
    String local(LocalAccount account) {
        return encode(
                claims(account.scope(), LOCAL, account.displayName(), account.email())
                        .claim(VERSION, account.sessionVersion()));
    }

    /** A session of someone the identity provider signed in. */
    String oidc(Scope scope, @Nullable String name, @Nullable String email) {
        return encode(claims(scope, OIDC, name, email));
    }

    private static JwtClaimsSet.Builder claims(
            Scope scope, String source, @Nullable String name, @Nullable String email) {
        // The real time, not the demo clock: decoders check expiry against it.
        Instant now = Instant.now();
        JwtClaimsSet.Builder claims =
                JwtClaimsSet.builder()
                        .issuer(ISSUER)
                        .subject(scope.userId())
                        .issuedAt(now)
                        .expiresAt(now.plus(TTL))
                        .claim(SOURCE, source)
                        .claim("tenant", scope.tenant())
                        .claim("workspace", scope.workspace())
                        .claim("roles", new ArrayList<>(scope.roles()))
                        .claim("attrs", scope.attributes())
                        .claim("clearance", scope.clearance());
        if (name != null && !name.isBlank()) {
            claims.claim("name", name);
        }
        if (email != null && !email.isBlank()) {
            claims.claim("email", email);
        }
        return claims;
    }

    private String encode(JwtClaimsSet.Builder claims) {
        return encoder.encode(
                        JwtEncoderParameters.from(
                                JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
                .getTokenValue();
    }

    /** How the user signed in when the platform issued the token, or null for other tokens. */
    static @Nullable String source(Jwt jwt) {
        return ISSUER.equals(String.valueOf(jwt.getClaims().get("iss")))
                ? jwt.getClaimAsString(SOURCE)
                : null;
    }

    static long version(Jwt jwt) {
        return jwt.getClaims().get(VERSION) instanceof Number n ? n.longValue() : -1;
    }
}

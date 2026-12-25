package io.staffos.governance.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.JWTParser;
import io.staffos.common.ScopeResolver;
import io.staffos.governance.limits.ResourceLimits;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Stateless JWT resource server with optional StaffOS gateway BFF session support. Health, API
 * docs, the StaffOS manifest and the dev token endpoint are open; every other API call needs a
 * token or verified gateway session.
 */
@Configuration
@EnableConfigurationProperties({SecurityProperties.class, ResourceLimits.class})
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(
            HttpSecurity http,
            SecurityProperties props,
            ObjectProvider<ScopeResolver> resolver,
            ObjectProvider<LocalAccountStore> accounts,
            ObjectProvider<StaffosAuthenticationFilter> staffosFilter)
            throws Exception {
        ScopeResolver grants = resolver.getIfAvailable(() -> ScopeResolver.IDENTITY);
        http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a ->
                        a.requestMatchers(
                                        HttpMethod.POST,
                                        "/api/v1/auth/login",
                                        "/api/v1/auth/sso/start",
                                        "/api/v1/auth/sso/token")
                                .permitAll()
                                .requestMatchers(HttpMethod.GET, "/api/v1/auth/options")
                                .permitAll()
                                .requestMatchers(
                                        "/actuator/health/**",
                                        "/actuator/health",
                                        "/v3/api-docs/**",
                                        "/.well-known/staffos-manifest.yaml",
                                        "/api/v1/dev/**",
                                        "/",
                                        "/index.html",
                                        "/favicon.ico",
                                        "/assets/**")
                                .permitAll()
                                .requestMatchers("/actuator/**")
                                .authenticated()
                                .requestMatchers("/api/**")
                                .authenticated()
                                .anyRequest()
                                .authenticated())
                .oauth2ResourceServer(o ->
                        o.jwt(j ->
                                j.jwtAuthenticationConverter(
                                        new JwtScopeConverter(
                                                grants, new SessionCheck(props, accounts)))))
                .addFilterAfter(
                        new TemporaryPasswordFilter(), BearerTokenAuthenticationFilter.class);
        StaffosAuthenticationFilter filter = staffosFilter.getIfAvailable();
        SecurityProperties.Staffos staffos = props.staffos();
        if (filter == null && staffos != null && staffos.enabled()) {
            filter = StaffosAuthenticationFilter.create(staffos, grants);
        }
        if (filter != null) {
            http.addFilterBefore(filter, BearerTokenAuthenticationFilter.class);
        }
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(SecurityProperties props) {
        JwtDecoder platform =
                NimbusJwtDecoder.withSecretKey(key(props)).macAlgorithm(MacAlgorithm.HS256).build();
        String issuer = props.issuerUri();
        if (issuer == null || !props.issuerConfigured()) {
            return platform;
        }
        // Discovery waits for the first such token: the provider being down must not keep the
        // platform
        // from starting or built-in accounts from signing in.
        JwtDecoder provider = new SupplierJwtDecoder(() -> JwtDecoders.fromIssuerLocation(issuer));
        return token -> {
            if (!signedByPlatform(token)) {
                return provider.decode(token);
            }
            Jwt jwt = platform.decode(token);
            if (SessionTokens.source(jwt) == null) {
                throw new BadJwtException("Not a token of the configured issuer");
            }
            return jwt;
        };
    }

    private static boolean signedByPlatform(String token) {
        try {
            return JWSAlgorithm.HS256.equals(JWTParser.parse(token).getHeader().getAlgorithm());
        } catch (ParseException e) {
            throw new BadJwtException("Malformed token", e);
        }
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    static SecretKey key(SecurityProperties props) {
        return new SecretKeySpec(props.jwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }
}

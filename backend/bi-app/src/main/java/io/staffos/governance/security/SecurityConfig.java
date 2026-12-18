package io.staffos.governance.security;

import io.staffos.common.ScopeResolver;
import io.staffos.governance.limits.ResourceLimits;
import java.nio.charset.StandardCharsets;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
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
      ObjectProvider<StaffosAuthenticationFilter> staffosFilter)
      throws Exception {
    ScopeResolver grants = resolver.getIfAvailable(() -> ScopeResolver.IDENTITY);
    http.csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a ->
            a.requestMatchers(HttpMethod.POST, "/api/v1/auth/login")
                .permitAll()
                .requestMatchers(
                    "/actuator/health/**",
                    "/actuator/health",
                    "/actuator/prometheus",
                    "/v3/api-docs/**",
                    "/.well-known/staffos-manifest.yaml",
                    "/api/v1/dev/**",
                    "/",
                    "/index.html",
                    "/assets/**")
                .permitAll()
                .requestMatchers("/api/**")
                .authenticated()
                .anyRequest()
                .permitAll())
        .oauth2ResourceServer(
            o -> o.jwt(j -> j.jwtAuthenticationConverter(new JwtScopeConverter(grants))));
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
    String issuerUri = props.issuerUri();
    if (issuerUri != null && !issuerUri.isBlank()) {
      return JwtDecoders.fromIssuerLocation(issuerUri);
    }
    return NimbusJwtDecoder.withSecretKey(key(props)).macAlgorithm(MacAlgorithm.HS256).build();
  }

  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  static SecretKey key(SecurityProperties props) {
    return new SecretKeySpec(props.jwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
  }
}

package io.staffos.governance.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

/** 管理端点在独立链上验明采集身份，不接受业务 JWT、管理员角色或网关会话。 */
@Configuration(proxyBeanMethods = false)
class MonitoringSecurity {
    @Bean
    @Order(1)
    SecurityFilterChain management(
            HttpSecurity http,
            @Value("${bi.monitoring.token:}") String token,
            @Value("${bi.monitoring.token-file:}") String file,
            @Value("${bi.monitoring.source:}") String source)
            throws Exception {
        var collector = Collector.from(token, file, source);
        return http.securityMatcher("/actuator/**")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(c -> c.disable())
                .exceptionHandling(e ->
                        e.authenticationEntryPoint((request, response, failure) ->
                                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED)))
                .authorizeHttpRequests(a ->
                        a.requestMatchers(
                                        HttpMethod.GET,
                                        "/actuator/health",
                                        "/actuator/health/liveness",
                                        "/actuator/health/readiness")
                                .permitAll()
                                .requestMatchers(HttpMethod.GET, "/actuator/prometheus")
                                .access((auth, context) ->
                                        new AuthorizationDecision(
                                                collector.allows(context.getRequest())))
                                .anyRequest()
                                .denyAll())
                .build();
    }

    /** 仅信任直连地址。令牌为空或配置有误时关闭采集，不影响业务启动。 */
    static final class Collector {
        private final byte[] expected;
        private final List<IpAddressMatcher> sources;

        private Collector(byte[] expected, List<IpAddressMatcher> sources) {
            this.expected = expected;
            this.sources = sources;
        }

        static Collector from(String token, String file, String source) {
            var disabled = new Collector(new byte[0], List.of());
            if (token.isBlank() && file.isBlank()) {
                return disabled;
            }
            try {
                String value = file.isBlank() ? token : Files.readString(Path.of(file)).strip();
                if ((!token.isBlank() && !file.isBlank())
                        || !value.matches("[A-Za-z0-9_-]{32,128}")
                        || !source.matches("[a-fA-F0-9:.]*")) {
                    throw new IllegalArgumentException();
                }
                var addresses =
                        source.isEmpty()
                                ? List.of(
                                        new IpAddressMatcher("127.0.0.1"),
                                        new IpAddressMatcher("::1"))
                                : List.of(new IpAddressMatcher(source));
                return new Collector(
                        ("Bearer " + value).getBytes(StandardCharsets.UTF_8), addresses);
            } catch (IOException | IllegalArgumentException e) {
                LoggerFactory.getLogger(MonitoringSecurity.class).warn("采集凭据或来源配置无效，已禁用指标读取");
                return disabled;
            }
        }

        boolean allows(HttpServletRequest request) {
            var headers = request.getHeaders("Authorization");
            if (!headers.hasMoreElements() || sources.stream().noneMatch(s -> s.matches(request))) {
                return false;
            }
            byte[] actual = headers.nextElement().getBytes(StandardCharsets.UTF_8);
            return !headers.hasMoreElements() && MessageDigest.isEqual(expected, actual);
        }
    }
}

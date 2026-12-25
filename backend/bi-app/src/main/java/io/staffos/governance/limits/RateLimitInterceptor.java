package io.staffos.governance.limits;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.staffos.governance.security.ScopeAuthentication;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Per-user request rate limit on the API, checked after authentication. Over the limit answers 429
 * with a RATE_LIMITED error body.
 */
public class RateLimitInterceptor implements HandlerInterceptor {
    private final RateLimiterRegistry registry;

    public RateLimitInterceptor(ResourceLimits limits) {
        this.registry =
                RateLimiterRegistry.of(
                        RateLimiterConfig.custom()
                                .limitForPeriod(limits.requestsPerMinute())
                                .limitRefreshPeriod(Duration.ofMinutes(1))
                                .timeoutDuration(Duration.ZERO)
                                .build());
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler)
            throws IOException {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a instanceof ScopeAuthentication s) {
            RateLimiter limiter =
                    registry.rateLimiter(s.scope().tenant() + "/" + s.scope().userId());
            if (!limiter.acquirePermission()) {
                res.setStatus(429);
                res.setContentType("application/json");
                res.setCharacterEncoding(StandardCharsets.UTF_8.name());
                res.getWriter()
                        .write(
                                "{\"code\":\"RATE_LIMITED\",\"message\":\"请求过于频繁，请稍后再试\",\"details\":{}}");
                return false;
            }
        }
        return true;
    }
}

package io.staffos.governance.limits;

import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.governance.security.ScopeAuthentication;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/** 认证后按租户、用户和固定操作类别限流。不同会话、文件和连接共享同类额度。 */
public class RateLimitInterceptor implements HandlerInterceptor {
    private static final String CHARGED = RateLimitInterceptor.class.getName() + ".charged";

    private record Key(String tenant, String user, RequestGroup group) {}

    private final Map<RequestGroup, RateLimiterConfig> configs = new EnumMap<>(RequestGroup.class);
    private final ConcurrentHashMap<Key, AtomicRateLimiter> active = new ConcurrentHashMap<>();
    private final Supplier<Long> nanos;

    public RateLimitInterceptor(ResourceLimits limits) {
        this(limits, System::nanoTime);
    }

    RateLimitInterceptor(ResourceLimits limits, Supplier<Long> nanos) {
        this.nanos = nanos;
        for (RequestGroup group : RequestGroup.values()) {
            int rate = limits.requestsByGroup().getOrDefault(group, limits.requestsPerMinute());
            configs.put(
                    group,
                    RateLimiterConfig.custom()
                            .limitForPeriod(rate)
                            .limitRefreshPeriod(Duration.ofMinutes(1))
                            .timeoutDuration(Duration.ZERO)
                            .build());
        }
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (req.getAttribute(CHARGED) != null
                || !(SecurityContextHolder.getContext().getAuthentication()
                        instanceof ScopeAuthentication s)) {
            return true;
        }
        String route =
                String.valueOf(req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        RequestGroup group = RequestGroup.of(req.getMethod(), route);
        acquire(s.scope().tenant(), s.scope().userId(), group);
        // 同一请求的异步完成派发不再扣一次。
        req.setAttribute(CHARGED, Boolean.TRUE);
        return true;
    }

    void acquire(String tenant, String user, RequestGroup group) {
        active.compute(
                new Key(tenant, user, group),
                (key, limiter) -> {
                    if (limiter == null) {
                        limiter = new AtomicRateLimiter(group.name(), configs.get(group), nanos);
                    }
                    if (!limiter.acquirePermission()) {
                        long wait = limiter.getDetailedMetrics().getNanosToWait();
                        long seconds = Math.max(1, Math.ceilDiv(wait, 1_000_000_000L));
                        throw new BiException(
                                ErrorCode.RATE_LIMITED,
                                group.label() + "过于频繁，请 " + seconds + " 秒后再试",
                                Map.of("retryAfterSeconds", seconds, "requestGroup", group.name()));
                    }
                    return limiter;
                });
    }

    /** 和申请使用相同的键锁，避免回收与正在通过的请求交错而重置额度。 */
    void releaseUnused() {
        active.keySet()
                .forEach(key ->
                        active.computeIfPresent(
                                key,
                                (k, limiter) ->
                                        limiter.getMetrics().getAvailablePermissions()
                                                        == configs.get(k.group())
                                                                .getLimitForPeriod()
                                                ? null
                                                : limiter));
    }
}

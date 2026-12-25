package io.staffos.app.config;

import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.governance.security.ScopeAuthentication;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Keeps the user directory current: each signed-in user's permissions are recorded when they
 * change, and otherwise at most every ten minutes. Scheduled runs use these to compute numbers for
 * users who are not signed in.
 */
@Component
public class ProfileRecorder implements HandlerInterceptor, WebMvcConfigurer {
    static final Duration EVERY = Duration.ofMinutes(10);

    private record Seen(Scope scope, String name, String email, Instant at) {}

    private final UserDirectory directory;
    private final Clock clock;
    private final Map<String, Seen> recent = new ConcurrentHashMap<>();

    public ProfileRecorder(UserDirectory directory, Clock clock) {
        this.directory = directory;
        this.clock = clock;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/**");
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof ScopeAuthentication a) {
            record(a);
        }
        return true;
    }

    void record(ScopeAuthentication a) {
        Scope s = a.identity();
        Instant now = clock.instant();
        String email = Objects.requireNonNullElse(a.email(), "");
        String key = s.tenant() + "/" + s.userId();
        Seen last = recent.get(key);
        boolean same =
                last != null
                        && last.scope().equals(s)
                        && last.name().equals(a.displayName())
                        && last.email().equals(email)
                        && last.at().plus(EVERY).isAfter(now);
        if (same) {
            return;
        }
        directory.record(new UserProfile(s, a.displayName(), a.email(), now));
        recent.put(key, new Seen(s, a.displayName(), email, now));
    }
}

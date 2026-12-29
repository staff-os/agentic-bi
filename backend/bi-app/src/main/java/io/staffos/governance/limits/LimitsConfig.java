package io.staffos.governance.limits;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers the API rate limit. */
@Configuration
public class LimitsConfig implements WebMvcConfigurer {
    private final RateLimitInterceptor interceptor;

    public LimitsConfig(ResourceLimits limits) {
        this.interceptor = new RateLimitInterceptor(limits);
    }

    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT5M")
    void releaseUnused() {
        interceptor.releaseUnused();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/api/**");
    }
}

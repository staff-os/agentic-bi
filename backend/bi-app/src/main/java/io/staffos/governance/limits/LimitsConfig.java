package io.staffos.governance.limits;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers the API rate limit. */
@Configuration
public class LimitsConfig implements WebMvcConfigurer {
    private final ResourceLimits limits;

    public LimitsConfig(ResourceLimits limits) {
        this.limits = limits;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new RateLimitInterceptor(limits)).addPathPatterns("/api/**");
    }
}

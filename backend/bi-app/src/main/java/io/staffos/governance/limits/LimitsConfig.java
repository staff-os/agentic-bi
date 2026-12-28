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
        // 页面回执单独限流，网络重连不能挤占提问配额。
        String receipt = "/api/v1/diagnostics/operations/*/receipt";
        registry.addInterceptor(new RateLimitInterceptor(limits)).addPathPatterns(receipt);
        registry.addInterceptor(new RateLimitInterceptor(limits))
                .addPathPatterns("/api/**")
                .excludePathPatterns(receipt);
    }
}

package io.staffos.app.diagnostics;

import io.staffos.common.OperationContext;
import io.staffos.governance.security.CurrentScope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 在参数校验和限流前分配服务端编号。异步任务结束和 HTTP 接收分开记账。 */
@Component
public class OperationInterceptor implements HandlerInterceptor, WebMvcConfigurer {
    private static final String KEY = OperationInterceptor.class.getName();
    private final Diagnostics diagnostics;

    private record Request(
            Operation operation, OperationContext.Binding binding, @Nullable String session) {}

    public OperationInterceptor(Diagnostics diagnostics) {
        this.diagnostics = diagnostics;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this)
                .order(-10)
                .addPathPatterns(
                        "/api/v1/sessions/*/messages",
                        "/api/v1/sessions/*/business-actions",
                        "/api/v1/plans/*/confirm",
                        "/api/v1/plans/*/reanalyze",
                        "/api/v1/plans/*/nodes/*");
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!(handler instanceof HandlerMethod method) || !"POST".equals(req.getMethod())) {
            return true;
        }
        String entry =
                switch (method.getMethod().getName()) {
                    case "message", "businessAction" -> "ASK";
                    case "confirm" -> "CONFIRM";
                    case "reanalyze" -> "REANALYZE";
                    case "edit" -> "EDIT";
                    default -> "";
                };
        if (!entry.isEmpty()) {
            var op =
                    new Operation(
                            CurrentScope.get(),
                            entry,
                            diagnostics,
                            diagnostics.startTrace(entry, req));
            String session = null;
            if ("ASK".equals(entry)
                    && req.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE)
                            instanceof Map<?, ?> vars
                    && vars.get("id") instanceof String sid) {
                session = sid;
            }
            res.setHeader("X-Operation-Id", op.id());
            req.setAttribute(KEY, new Request(op, OperationContext.bind(op), session));
        }
        return true;
    }

    static void flush(HttpServletRequest req, int status) {
        if (req.getAttribute(KEY) instanceof Request request) {
            request.operation().response(status, request.session());
        }
    }

    @Override
    public void afterCompletion(
            HttpServletRequest req,
            HttpServletResponse res,
            Object handler,
            @Nullable Exception ex) {
        if (req.getAttribute(KEY) instanceof Request request) {
            try (var ignored = request.binding()) {
                request.operation().response(ex == null ? res.getStatus() : 500, request.session());
            }
        }
    }
}

package io.staffos.governance.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** An account with a temporary password can do nothing but choose its own. */
final class TemporaryPasswordFilter extends OncePerRequestFilter {
    static final String REASON = "PASSWORD_CHANGE_REQUIRED";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean blocked =
                SecurityContextHolder.getContext().getAuthentication()
                                instanceof ScopeAuthentication a
                        && a.passwordChangeRequired()
                        && !request.getRequestURI()
                                .substring(request.getContextPath().length())
                                .startsWith("/api/v1/auth/");
        if (!blocked) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter()
                .write(
                        "{\"code\":\"PERMISSION_DENIED\",\"message\":\"请先修改临时密码\",\"details\":{\"reason\":\""
                                + REASON
                                + "\"}}");
    }
}

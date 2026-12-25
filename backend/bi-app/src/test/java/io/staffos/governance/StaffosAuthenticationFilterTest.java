package io.staffos.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.Scope;
import io.staffos.common.ScopeResolver;
import io.staffos.governance.security.AuthController;
import io.staffos.governance.security.ScopeAuthentication;
import io.staffos.governance.security.SecurityProperties;
import io.staffos.governance.security.StaffosAuthenticationFilter;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StaffosAuthenticationFilterTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-17T06:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static SecurityProperties.Staffos config(Duration ttl) {
        return new SecurityProperties.Staffos(
                true, "http://platform-gateway:20000", "bi", "STAFFOS_SID", ttl);
    }

    private static JsonNode mePayload(
            long userId,
            long tenantId,
            String username,
            String realName,
            boolean superAdmin,
            List<String> roles,
            List<String> permissions,
            List<String> products,
            boolean enabled,
            boolean locked,
            boolean pwdMustChange,
            String expireAt) {
        Map<String, Object> user = new java.util.LinkedHashMap<>();
        user.put("userId", userId);
        user.put("tenantId", tenantId);
        user.put("username", username);
        user.put("realName", realName);
        user.put("email", username + "@example.com");
        if (!enabled) {
            user.put("enabled", false);
        }
        if (locked) {
            user.put("locked", true);
        }
        user.put("pwdMustChange", pwdMustChange);
        user.put("accountExpireAt", expireAt);
        List<Map<String, Object>> productList =
                products.stream().map(k -> Map.<String, Object>of("productKey", k)).toList();
        return JSON.valueToTree(
                Map.of(
                        "code",
                        200,
                        "data",
                        Map.of(
                                "user",
                                user,
                                "superAdmin",
                                superAdmin,
                                "roles",
                                roles,
                                "permissions",
                                permissions,
                                "products",
                                productList)));
    }

    private static MockHttpServletRequest request(String sid, String userId, String tenantId) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/auth/me");
        if (sid != null) {
            req.setCookies(new Cookie("STAFFOS_SID", sid));
            req.addHeader("X-Platform-Session-Id", sid);
        }
        if (userId != null) {
            req.addHeader("X-Platform-User-Id", userId);
        }
        if (tenantId != null) {
            req.addHeader("X-Platform-Tenant-Id", tenantId);
        }
        return req;
    }

    @Test
    void authenticatesSuperAdminAndCachesContext() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        JsonNode payload =
                mePayload(
                        2001L,
                        0L,
                        "admin",
                        "平台管理员",
                        true,
                        List.of("ROLE_SUPER_ADMIN"),
                        List.of("bi:entry"),
                        List.of("bi"),
                        true,
                        false,
                        false,
                        null);
        StaffosAuthenticationFilter filter =
                new StaffosAuthenticationFilter(
                        config(Duration.ofSeconds(15)),
                        ScopeResolver.IDENTITY,
                        (cookie, sid) -> {
                            calls.incrementAndGet();
                            return payload;
                        },
                        CLOCK);

        filter.doFilter(
                request("sid-admin-1", "2001", "0"),
                new MockHttpServletResponse(),
                new MockFilterChain());
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isInstanceOf(ScopeAuthentication.class);
        ScopeAuthentication sa = (ScopeAuthentication) auth;
        assertThat(sa.scope().userId()).isEqualTo("admin");
        assertThat(sa.scope().tenant()).isEqualTo("0");
        assertThat(sa.scope().isAdmin()).isTrue();
        assertThat(sa.scope().clearance()).isEqualTo(3);
        assertThat(sa.displayName()).isEqualTo("平台管理员");

        AuthController.Me me = new AuthController().me();
        assertThat(me.authMode()).isEqualTo("staffos");
        assertThat(me.userId()).isEqualTo("admin");
        assertThat(me.displayName()).isEqualTo("平台管理员");

        SecurityContextHolder.clearContext();
        filter.doFilter(
                request("sid-admin-1", "2001", "0"),
                new MockHttpServletResponse(),
                new MockFilterChain());
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void mapsStewardAnalystAndViewerRoles() throws Exception {
        JsonNode stewardPayload =
                mePayload(
                        2002L,
                        1L,
                        "sam",
                        "数据管理员",
                        false,
                        List.of("bi:steward"),
                        List.of("bi:entry", "bi:steward:manage"),
                        List.of("bi"),
                        true,
                        false,
                        false,
                        "2027-01-01T00:00:00Z");
        StaffosAuthenticationFilter stewardFilter =
                new StaffosAuthenticationFilter(
                        config(Duration.ZERO),
                        ScopeResolver.IDENTITY,
                        (c, s) -> stewardPayload,
                        CLOCK);
        stewardFilter.doFilter(
                request("sid-sam", "2002", "1"),
                new MockHttpServletResponse(),
                new MockFilterChain());
        ScopeAuthentication sa =
                (ScopeAuthentication) SecurityContextHolder.getContext().getAuthentication();
        assertThat(sa.scope().roles()).contains(Scope.DATA_STEWARD, "analyst", "sql_explorer");
        assertThat(sa.scope().clearance()).isEqualTo(2);

        SecurityContextHolder.clearContext();
        JsonNode analystPayload =
                mePayload(
                        2003L,
                        1L,
                        "alice",
                        "",
                        false,
                        List.of("bi:analyst"),
                        List.of("bi:entry", "bi:dashboard:edit"),
                        List.of("bi"),
                        true,
                        false,
                        false,
                        null);
        new StaffosAuthenticationFilter(
                        config(Duration.ZERO),
                        ScopeResolver.IDENTITY,
                        (c, s) -> analystPayload,
                        CLOCK)
                .doFilter(
                        request("sid-alice", "2003", "1"),
                        new MockHttpServletResponse(),
                        new MockFilterChain());
        ScopeAuthentication analyst =
                (ScopeAuthentication) SecurityContextHolder.getContext().getAuthentication();
        assertThat(analyst.scope().roles()).containsExactly("analyst");
        assertThat(analyst.scope().clearance()).isEqualTo(1);
        assertThat(analyst.displayName()).isEqualTo("alice");

        SecurityContextHolder.clearContext();
        JsonNode viewerPayload =
                mePayload(
                        2004L,
                        1L,
                        "guest",
                        "访客",
                        false,
                        List.of("bi:viewer"),
                        List.of("bi:entry", "bi:sql:explore"),
                        List.of("bi"),
                        true,
                        false,
                        false,
                        null);
        new StaffosAuthenticationFilter(
                        config(Duration.ZERO),
                        ScopeResolver.IDENTITY,
                        (c, s) -> viewerPayload,
                        CLOCK)
                .doFilter(
                        request("sid-guest", "2004", "1"),
                        new MockHttpServletResponse(),
                        new MockFilterChain());
        ScopeAuthentication viewer =
                (ScopeAuthentication) SecurityContextHolder.getContext().getAuthentication();
        assertThat(viewer.scope().roles()).containsExactlyInAnyOrder("viewer", "sql_explorer");
        assertThat(viewer.scope().clearance()).isEqualTo(0);
    }

    @Test
    void rejectsMissingHeadersInactiveAccountsAndUnassignedProducts() throws Exception {
        JsonNode active =
                mePayload(
                        2005L,
                        0L,
                        "bob",
                        "Bob",
                        false,
                        List.of("bi:viewer"),
                        List.of("bi:entry"),
                        List.of("askdata"),
                        true,
                        false,
                        false,
                        null);
        StaffosAuthenticationFilter noProduct =
                new StaffosAuthenticationFilter(
                        config(Duration.ZERO), ScopeResolver.IDENTITY, (c, s) -> active, CLOCK);
        noProduct.doFilter(
                request("sid-bob", "2005", "0"),
                new MockHttpServletResponse(),
                new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        JsonNode expired =
                mePayload(
                        2005L,
                        0L,
                        "bob",
                        "Bob",
                        false,
                        List.of("bi:viewer"),
                        List.of("bi:entry"),
                        List.of("bi"),
                        true,
                        false,
                        false,
                        "2026-12-16T00:00:00Z");
        new StaffosAuthenticationFilter(
                        config(Duration.ZERO), ScopeResolver.IDENTITY, (c, s) -> expired, CLOCK)
                .doFilter(
                        request("sid-bob", "2005", "0"),
                        new MockHttpServletResponse(),
                        new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        // Header mismatch and Bearer bypass
        MockHttpServletRequest bearer = request("sid-bob", "2005", "0");
        bearer.addHeader("Authorization", "Bearer some-jwt");
        noProduct.doFilter(bearer, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        MockHttpServletRequest mismatch = request("sid-bob", "9999", "0");
        new StaffosAuthenticationFilter(
                        config(Duration.ZERO),
                        ScopeResolver.IDENTITY,
                        (c, s) ->
                                mePayload(
                                        2005L,
                                        0L,
                                        "bob",
                                        "Bob",
                                        true,
                                        List.of(),
                                        List.of(),
                                        List.of("bi"),
                                        true,
                                        false,
                                        false,
                                        null),
                        CLOCK)
                .doFilter(mismatch, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void requiresGatewayUrlWhenCreatingHttpBackedFilter() {
        SecurityProperties.Staffos blank =
                new SecurityProperties.Staffos(true, " ", null, null, null);
        assertThat(blank.resolvedProductKey()).isEqualTo("bi");
        assertThat(blank.resolvedSessionCookie()).isEqualTo("STAFFOS_SID");
        assertThat(blank.resolvedCacheTtl()).isEqualTo(Duration.ofSeconds(15));
        assertThatThrownBy(() -> StaffosAuthenticationFilter.create(blank, ScopeResolver.IDENTITY))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void validatesMutationOriginAcrossGatewayHeadersAndBlocksCrossSiteCsrf() throws Exception {
        JsonNode adminPayload =
                mePayload(
                        2001L,
                        0L,
                        "admin",
                        "平台管理员",
                        true,
                        List.of("ROLE_SUPER_ADMIN"),
                        List.of("bi:entry"),
                        List.of("bi"),
                        true,
                        false,
                        false,
                        null);
        StaffosAuthenticationFilter filter =
                new StaffosAuthenticationFilter(
                        config(Duration.ZERO),
                        ScopeResolver.IDENTITY,
                        (cookie, sid) -> adminPayload,
                        CLOCK);

        // 1. RFC 7239 Forwarded header from Spring Cloud Gateway
        MockHttpServletRequest forwarded =
                new MockHttpServletRequest("POST", "/api/v1/semantic/impact/preview");
        forwarded.setServerName("bi-api");
        forwarded.setCookies(new Cookie("STAFFOS_SID", "sid-1"));
        forwarded.addHeader("X-Platform-Session-Id", "sid-1");
        forwarded.addHeader("X-Platform-User-Id", "2001");
        forwarded.addHeader("X-Platform-Tenant-Id", "0");
        forwarded.addHeader("Origin", "http://10.0.14.60:20000");
        forwarded.addHeader("Forwarded", "proto=http;host=\"10.0.14.60:20000\";for=10.0.14.1");
        filter.doFilter(forwarded, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();

        // 2. Internal Docker service host without Forwarded/X-Forwarded-Host, JSON API POST
        SecurityContextHolder.clearContext();
        MockHttpServletRequest internalJson =
                new MockHttpServletRequest("POST", "/api/v1/semantic/impact/preview");
        internalJson.setServerName("bi-api");
        internalJson.setContentType("application/json;charset=UTF-8");
        internalJson.setCookies(new Cookie("STAFFOS_SID", "sid-1"));
        internalJson.addHeader("X-Platform-Session-Id", "sid-1");
        internalJson.addHeader("X-Platform-User-Id", "2001");
        internalJson.addHeader("X-Platform-Tenant-Id", "0");
        internalJson.addHeader("Origin", "http://10.0.14.60:20000");
        filter.doFilter(internalJson, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();

        // 2b. Empty-body POST (e.g. datasource connection test) with X-Requested-With header
        SecurityContextHolder.clearContext();
        MockHttpServletRequest emptyPost =
                new MockHttpServletRequest("POST", "/api/v1/datasources/oracle_test/test");
        emptyPost.setServerName("bi-api");
        emptyPost.setCookies(new Cookie("STAFFOS_SID", "sid-1"));
        emptyPost.addHeader("X-Platform-Session-Id", "sid-1");
        emptyPost.addHeader("X-Platform-User-Id", "2001");
        emptyPost.addHeader("X-Platform-Tenant-Id", "0");
        emptyPost.addHeader("Origin", "http://10.0.14.60:20000");
        emptyPost.addHeader("X-Requested-With", "fetch");
        filter.doFilter(emptyPost, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();

        // 2c. DELETE behind internal host without forwarded host is CORS-preflighted
        SecurityContextHolder.clearContext();
        MockHttpServletRequest internalDelete =
                new MockHttpServletRequest("DELETE", "/api/v1/datasources/oracle_test");
        internalDelete.setServerName("bi-api");
        internalDelete.setCookies(new Cookie("STAFFOS_SID", "sid-1"));
        internalDelete.addHeader("X-Platform-Session-Id", "sid-1");
        internalDelete.addHeader("X-Platform-User-Id", "2001");
        internalDelete.addHeader("X-Platform-Tenant-Id", "0");
        internalDelete.addHeader("Origin", "http://10.0.14.60:20000");
        filter.doFilter(internalDelete, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();

        // 3. Cross-site form POST behind internal host without forwarded host is still blocked
        SecurityContextHolder.clearContext();
        MockHttpServletRequest crossSiteForm =
                new MockHttpServletRequest("POST", "/api/v1/semantic/impact/preview");
        crossSiteForm.setServerName("bi-api");
        crossSiteForm.setContentType("application/x-www-form-urlencoded");
        crossSiteForm.setCookies(new Cookie("STAFFOS_SID", "sid-1"));
        crossSiteForm.addHeader("X-Platform-Session-Id", "sid-1");
        crossSiteForm.addHeader("X-Platform-User-Id", "2001");
        crossSiteForm.addHeader("X-Platform-Tenant-Id", "0");
        crossSiteForm.addHeader("Origin", "https://evil.example.com");
        filter.doFilter(crossSiteForm, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        // 4. Explicit cross-site Sec-Fetch-Site is always blocked even for JSON
        SecurityContextHolder.clearContext();
        MockHttpServletRequest crossSiteFetch =
                new MockHttpServletRequest("POST", "/api/v1/semantic/impact/preview");
        crossSiteFetch.setServerName("bi-api");
        crossSiteFetch.setContentType("application/json");
        crossSiteFetch.setCookies(new Cookie("STAFFOS_SID", "sid-1"));
        crossSiteFetch.addHeader("X-Platform-Session-Id", "sid-1");
        crossSiteFetch.addHeader("X-Platform-User-Id", "2001");
        crossSiteFetch.addHeader("X-Platform-Tenant-Id", "0");
        crossSiteFetch.addHeader("Origin", "https://evil.example.com");
        crossSiteFetch.addHeader("Sec-Fetch-Site", "cross-site");
        filter.doFilter(crossSiteFetch, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        // 5. Mismatched X-Forwarded-Host is blocked even for JSON
        SecurityContextHolder.clearContext();
        MockHttpServletRequest mismatchXfh =
                new MockHttpServletRequest("POST", "/api/v1/semantic/impact/preview");
        mismatchXfh.setServerName("bi-api");
        mismatchXfh.setContentType("application/json");
        mismatchXfh.setCookies(new Cookie("STAFFOS_SID", "sid-1"));
        mismatchXfh.addHeader("X-Platform-Session-Id", "sid-1");
        mismatchXfh.addHeader("X-Platform-User-Id", "2001");
        mismatchXfh.addHeader("X-Platform-Tenant-Id", "0");
        mismatchXfh.addHeader("Origin", "https://evil.example.com");
        mismatchXfh.addHeader("X-Forwarded-Host", "10.0.14.60:20000");
        filter.doFilter(mismatchXfh, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}

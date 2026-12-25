package io.staffos.governance.security;

import io.staffos.common.Scope;
import io.staffos.common.ScopeResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Authenticates requests forwarded by the StaffOS gateway using its BFF session cookie ({@code
 * STAFFOS_SID}) and trusted headers ({@code X-Platform-*}), verified against the internal gateway
 * {@code /auth/me} endpoint.
 */
public final class StaffosAuthenticationFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(StaffosAuthenticationFilter.class);
    private static final Pattern SID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final int MAX_CACHE_SIZE = 2048;

    /** Fetches the StaffOS {@code /auth/me} JSON payload for a BFF session id. */
    @FunctionalInterface
    public interface SessionClient {
        @Nullable JsonNode fetchMe(String sessionCookieName, String sessionId);
    }

    private record CachedContext(JsonNode payload, Instant expiresAt) {}

    private final SecurityProperties.Staffos config;
    private final ScopeResolver resolver;
    private final SessionClient client;
    private final Clock clock;
    private final ConcurrentHashMap<String, CachedContext> cache = new ConcurrentHashMap<>();

    public StaffosAuthenticationFilter(
            SecurityProperties.Staffos config,
            ScopeResolver resolver,
            SessionClient client,
            Clock clock) {
        this.config = config;
        this.resolver = resolver;
        this.client = client;
        this.clock = clock;
    }

    /** Creates a filter backed by an HTTP client talking to {@code config.gatewayUrl()}. */
    public static StaffosAuthenticationFilter create(
            SecurityProperties.Staffos config, ScopeResolver resolver) {
        String rawUrl = config.gatewayUrl();
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalStateException(
                    "bi.security.staffos.gateway-url must be set when enabled");
        }
        String baseUrl =
                rawUrl.endsWith("/") ? rawUrl.substring(0, rawUrl.length() - 1) : rawUrl.trim();
        URI meUri = URI.create(baseUrl + "/auth/me");
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        JsonMapper mapper = JsonMapper.builder().build();
        SessionClient httpClient =
                (cookieName, sid) -> fetchFromGateway(http, mapper, meUri, cookieName, sid);
        return new StaffosAuthenticationFilter(config, resolver, httpClient, Clock.systemUTC());
    }

    private static @Nullable JsonNode fetchFromGateway(
            HttpClient http, JsonMapper mapper, URI meUri, String cookieName, String sid) {
        try {
            HttpRequest req =
                    HttpRequest.newBuilder(meUri)
                            .timeout(Duration.ofSeconds(4))
                            .header("Cookie", cookieName + "=" + sid)
                            .header("Accept", "application/json")
                            .GET()
                            .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200 || resp.body() == null || resp.body().isBlank()) {
                return null;
            }
            return mapper.readTree(resp.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("Interrupted while verifying StaffOS session against {}", meUri);
            return null;
        } catch (IOException | RuntimeException e) {
            LOG.warn("Failed to verify StaffOS session against {}: {}", meUri, e.getMessage());
            return null;
        }
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() == null
                && !hasBearerAuthorization(request)) {
            ScopeAuthentication auth = authenticate(request);
            if (auth != null) {
                SecurityContextHolder.getContext().setAuthentication(auth);
            }
        }
        chain.doFilter(request, response);
    }

    private static boolean hasBearerAuthorization(HttpServletRequest request) {
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        return auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7);
    }

    private static boolean isSameOriginForMutation(HttpServletRequest request) {
        String method = request.getMethod();
        if ("GET".equalsIgnoreCase(method)
                || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method)
                || "TRACE".equalsIgnoreCase(method)) {
            return true;
        }
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin == null || origin.isBlank()) {
            return true;
        }
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if (fetchSite != null && !fetchSite.isBlank()) {
            String site = fetchSite.strip().toLowerCase(Locale.ROOT);
            if ("same-origin".equals(site) || "none".equals(site)) {
                return true;
            }
            if ("cross-site".equals(site)) {
                return false;
            }
        }
        String originHost;
        try {
            originHost = URI.create(origin.strip()).getHost();
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (originHost == null || originHost.isBlank()) {
            return false;
        }
        String normalizedOrigin = stripBrackets(originHost.strip());
        List<String> forwardedHosts = collectForwardedHosts(request);
        if (!forwardedHosts.isEmpty()) {
            for (String candidate : forwardedHosts) {
                if (normalizedOrigin.equalsIgnoreCase(candidate)) {
                    return true;
                }
            }
            return false;
        }
        String serverHost = stripBrackets(request.getServerName());
        if (normalizedOrigin.equalsIgnoreCase(serverHost)) {
            return true;
        }
        return isInternalServiceHost(serverHost) && isCorsPreflightedRequest(request);
    }

    private static boolean isCorsPreflightedRequest(HttpServletRequest request) {
        String method = request.getMethod();
        if (!"POST".equalsIgnoreCase(method)) {
            return true;
        }
        String requestedWith = request.getHeader("X-Requested-With");
        if (requestedWith != null && !requestedWith.isBlank()) {
            return true;
        }
        return isCorsPreflightedContentType(request.getContentType());
    }

    private static List<String> collectForwardedHosts(HttpServletRequest request) {
        List<String> hosts = new ArrayList<>();
        String xfh = request.getHeader("X-Forwarded-Host");
        if (xfh != null && !xfh.isBlank()) {
            for (String part : xfh.split(",")) {
                String host = extractHost(part);
                if (!host.isEmpty()) {
                    hosts.add(host);
                }
            }
        }
        String forwarded = request.getHeader("Forwarded");
        if (forwarded != null && !forwarded.isBlank()) {
            for (String entry : forwarded.split(",")) {
                for (String param : entry.split(";")) {
                    String trimmed = param.strip();
                    if (trimmed.length() > 5 && trimmed.regionMatches(true, 0, "host=", 0, 5)) {
                        String raw = trimmed.substring(5).strip();
                        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                            raw = raw.substring(1, raw.length() - 1);
                        }
                        String host = extractHost(raw);
                        if (!host.isEmpty()) {
                            hosts.add(host);
                        }
                    }
                }
            }
        }
        return hosts;
    }

    private static String extractHost(String hostWithOptionalPort) {
        String trimmed = hostWithOptionalPort == null ? "" : hostWithOptionalPort.strip();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.startsWith("[")) {
            int end = trimmed.indexOf(']');
            return end > 1 ? trimmed.substring(1, end).strip() : "";
        }
        int colon = trimmed.indexOf(':');
        return (colon >= 0 ? trimmed.substring(0, colon) : trimmed).strip();
    }

    private static String stripBrackets(@Nullable String host) {
        if (host == null) {
            return "";
        }
        String trimmed = host.strip();
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static boolean isInternalServiceHost(String host) {
        return !host.isEmpty()
                && !host.contains(".")
                && !host.contains(":")
                && !"localhost".equalsIgnoreCase(host);
    }

    private static boolean isCorsPreflightedContentType(@Nullable String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        int semicolon = contentType.indexOf(';');
        String mediaType =
                (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType)
                        .strip()
                        .toLowerCase(Locale.ROOT);
        return !mediaType.isEmpty()
                && !"application/x-www-form-urlencoded".equals(mediaType)
                && !"multipart/form-data".equals(mediaType)
                && !"text/plain".equals(mediaType);
    }

    private record GatewayHeaders(String sid, String userId, String tenantId) {}

    private @Nullable ScopeAuthentication authenticate(HttpServletRequest request) {
        if (!isSameOriginForMutation(request)) {
            LOG.warn(
                    "Rejected cross-origin {} request with StaffOS session cookie (origin={},"
                            + " serverHost={})",
                    request.getMethod(),
                    request.getHeader(HttpHeaders.ORIGIN),
                    request.getServerName());
            return null;
        }
        GatewayHeaders headers = extractGatewayHeaders(request);
        if (headers == null) {
            return null;
        }
        JsonNode payload = resolvePayload(headers.sid());
        if (payload == null || payload.path("code").asInt(-1) != 200) {
            return null;
        }
        JsonNode data = payload.path("data");
        JsonNode user = data.path("user");
        if (!isUserActive(user) || !matchesGatewayIdentity(user, headers)) {
            return null;
        }
        boolean superAdmin = data.path("superAdmin").asBoolean(false);
        if (!superAdmin && !hasProductAccess(data.path("products"), config.resolvedProductKey())) {
            return null;
        }
        return buildAuthentication(headers.sid(), data, user, superAdmin);
    }

    private @Nullable GatewayHeaders extractGatewayHeaders(HttpServletRequest request) {
        String sid = extractSessionId(request, config.resolvedSessionCookie());
        if (sid == null || !SID_PATTERN.matcher(sid).matches()) {
            return null;
        }
        if (!sid.equals(request.getHeader("X-Platform-Session-Id"))) {
            return null;
        }
        String headerUserId = request.getHeader("X-Platform-User-Id");
        String headerTenantId = request.getHeader("X-Platform-Tenant-Id");
        if (headerUserId == null
                || headerUserId.isBlank()
                || headerTenantId == null
                || headerTenantId.isBlank()) {
            return null;
        }
        return new GatewayHeaders(sid, headerUserId.trim(), headerTenantId.trim());
    }

    private static boolean matchesGatewayIdentity(JsonNode user, GatewayHeaders headers) {
        long userId = user.path("userId").asLong(-1L);
        long tenantId = user.path("tenantId").asLong(-1L);
        return userId >= 0
                && tenantId >= 0
                && Long.toString(userId).equals(headers.userId())
                && Long.toString(tenantId).equals(headers.tenantId());
    }

    private ScopeAuthentication buildAuthentication(
            String sid, JsonNode data, JsonNode user, boolean superAdmin) {
        long userId = user.path("userId").asLong(-1L);
        long tenantId = user.path("tenantId").asLong(-1L);
        String username = nonBlankOr(user.path("username").asString(""), Long.toString(userId));
        String displayName = nonBlankOr(user.path("realName").asString(""), username);
        String rawEmail = user.hasNonNull("email") ? user.path("email").asString("") : "";
        String email = rawEmail.isBlank() ? null : rawEmail;

        MappedAccess access =
                mapAccess(
                        superAdmin,
                        readStringSet(data.path("roles")),
                        readStringSet(data.path("permissions")));
        Scope identity =
                new Scope(
                        Long.toString(tenantId),
                        "default",
                        username,
                        access.roles(),
                        Map.of(),
                        access.clearance());
        Scope effective = resolver.resolve(identity);
        return new ScopeAuthentication(effective, identity, "staffos:" + sid, displayName, email);
    }

    private static String nonBlankOr(String value, String fallback) {
        return value.isBlank() ? fallback : value;
    }

    private @Nullable JsonNode resolvePayload(String sid) {
        Instant now = clock.instant();
        Duration ttl = config.resolvedCacheTtl();
        if (!ttl.isZero()) {
            CachedContext cached = cache.get(sid);
            if (cached != null && cached.expiresAt().isAfter(now)) {
                return cached.payload();
            }
        }
        JsonNode fresh = client.fetchMe(config.resolvedSessionCookie(), sid);
        if (fresh == null) {
            cache.remove(sid);
            return null;
        }
        if (!ttl.isZero()) {
            if (cache.size() >= MAX_CACHE_SIZE) {
                cache.entrySet().removeIf(e -> !e.getValue().expiresAt().isAfter(now));
            }
            cache.put(sid, new CachedContext(fresh, now.plus(ttl)));
        }
        return fresh;
    }

    private boolean isUserActive(JsonNode user) {
        if (!user.path("enabled").asBoolean(true)
                || user.path("locked").asBoolean(false)
                || user.path("pwdMustChange").asBoolean(false)) {
            return false;
        }
        if (user.hasNonNull("accountExpireAt")) {
            String raw = user.path("accountExpireAt").asString("");
            if (!raw.isBlank()) {
                try {
                    if (!Instant.parse(raw).isAfter(clock.instant())) {
                        return false;
                    }
                } catch (RuntimeException e) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean hasProductAccess(JsonNode products, String productKey) {
        if (!products.isArray()) {
            return false;
        }
        for (JsonNode p : products) {
            if (productKey.equals(p.path("productKey").asString(""))) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> readStringSet(JsonNode node) {
        Set<String> out = new LinkedHashSet<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                String text = item.asString("");
                if (!text.isBlank()) {
                    out.add(text);
                }
            }
        }
        return out;
    }

    private static @Nullable String extractSessionId(
            HttpServletRequest request, String cookieName) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        String found = null;
        for (Cookie c : cookies) {
            if (cookieName.equals(c.getName())) {
                if (found != null) {
                    return null;
                }
                found = c.getValue();
            }
        }
        return found;
    }

    private record MappedAccess(Set<String> roles, int clearance) {}

    static MappedAccess mapAccess(
            boolean superAdmin, Set<String> staffosRoles, Set<String> staffosPermissions) {
        Set<String> roles = new LinkedHashSet<>();
        int clearance;
        if (superAdmin
                || staffosRoles.contains("ROLE_SUPER_ADMIN")
                || staffosRoles.contains("ROLE_SYS_ADMIN")
                || staffosRoles.contains("bi:admin")
                || staffosPermissions.contains("bi:permission:admin")) {
            roles.add(Scope.ADMIN);
            roles.add(Scope.DATA_STEWARD);
            roles.add("analyst");
            roles.add("supply_analyst");
            roles.add("sql_explorer");
            clearance = 3;
        } else if (staffosRoles.contains("bi:steward")
                || staffosPermissions.contains("bi:steward:manage")) {
            roles.add(Scope.DATA_STEWARD);
            roles.add("analyst");
            roles.add("supply_analyst");
            roles.add("sql_explorer");
            clearance = 2;
        } else if (staffosRoles.contains("bi:analyst")
                || staffosPermissions.contains("bi:dashboard:edit")) {
            roles.add("analyst");
            clearance = 1;
        } else {
            roles.add("viewer");
            clearance = 0;
        }
        if (staffosPermissions.contains("bi:sql:explore")) {
            roles.add("sql_explorer");
        }
        return new MappedAccess(roles, clearance);
    }
}

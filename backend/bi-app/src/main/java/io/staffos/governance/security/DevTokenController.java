package io.staffos.governance.security;

import io.staffos.common.Scope;
import io.staffos.common.directory.UserProfile;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Issues tokens for the demo users. Only in the dev and e2e profiles; production signs users in
 * through the company's OIDC provider.
 */
@RestController
@Profile({"dev", "e2e"})
@RequestMapping("/api/v1/dev")
public class DevTokenController {
    /** Demo users: roles, row attributes and clearance. */
    static final Map<String, Map<String, Object>> USERS =
            Map.of(
                    "alice", user("华东分析师", List.of("analyst"), Map.of("area", List.of("华东")), 1),
                    "bob", user("华南分析师", List.of("analyst"), Map.of("area", List.of("华南")), 1),
                    "sam",
                            user(
                                    "数据管理员",
                                    List.of(
                                            "analyst",
                                            "data_steward",
                                            "supply_analyst",
                                            "sql_explorer"),
                                    Map.of("area", List.of("华东", "华南", "华北")),
                                    2),
                    "guest", user("访客", List.of("viewer"), Map.of("area", List.of("华东")), 0),
                    "ada", user("平台管理员", List.of("admin"), Map.of(), 3));

    private final JwtEncoder encoder;

    public DevTokenController(SecurityProperties props) {
        this.encoder = NimbusJwtEncoder.withSecretKey(SecurityConfig.key(props)).build();
    }

    /**
     * The demo users as directory entries, so they can be picked as recipients before they first sign
     * in.
     *
     * @param seen when to record them as last seen
     * @return one profile per demo user
     */
    public static List<UserProfile> profiles(Instant seen) {
        return USERS.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> {
                    Map<String, Object> u = e.getValue();
                    List<String> roles = strings(u.get("roles"));
                    Map<String, List<String>> attrs = new LinkedHashMap<>();
                    if (u.get("attrs") instanceof Map<?, ?> m) {
                        m.forEach((k, v) -> attrs.put(String.valueOf(k), strings(v)));
                    }
                    Scope scope =
                            new Scope(
                                    "t1",
                                    "w1",
                                    e.getKey(),
                                    new LinkedHashSet<>(roles),
                                    attrs,
                                    ((Number) u.get("clearance")).intValue());
                    return new UserProfile(
                            scope, (String) u.get("name"), e.getKey() + "@example.com", seen);
                })
                .toList();
    }

    private static List<String> strings(@Nullable Object value) {
        return value instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
    }

    private static Map<String, Object> user(
            String name, List<String> roles, Map<String, Object> attrs, int clearance) {
        return Map.of("name", name, "roles", roles, "attrs", attrs, "clearance", clearance);
    }

    @GetMapping("/users")
    public Map<String, Map<String, Object>> users() {
        return USERS;
    }

    @PostMapping("/token/{user}")
    public Map<String, Object> token(@PathVariable String user) {
        Map<String, Object> u = USERS.get(user);
        if (u == null) {
            throw new io.staffos.common.BiException(
                    io.staffos.common.ErrorCode.NOT_FOUND, "No demo user " + user);
        }
        Instant now = Instant.now();
        JwtClaimsSet claims =
                JwtClaimsSet.builder()
                        .subject(user)
                        .issuedAt(now)
                        .expiresAt(now.plus(Duration.ofHours(8)))
                        .claim("tenant", "t1")
                        .claim("workspace", "w1")
                        .claim("name", u.get("name"))
                        .claim("email", user + "@example.com")
                        .claim("roles", u.get("roles"))
                        .claim("attrs", u.get("attrs"))
                        .claim("clearance", u.get("clearance"))
                        .build();
        String token =
                encoder.encode(
                                JwtEncoderParameters.from(
                                        JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                        .getTokenValue();
        return Map.of("token", token, "user", user, "name", u.get("name"));
    }
}

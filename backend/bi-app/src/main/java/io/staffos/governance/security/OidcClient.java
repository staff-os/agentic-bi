package io.staffos.governance.security;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Browser sign-in through the OIDC issuer: authorization code flow with PKCE, state and nonce. The
 * server keeps nothing between the two steps. What it must recognize again goes to the browser as a
 * short-lived signed transaction and comes back with the code.
 */
@Component
public class OidcClient {
    private static final Logger LOG = LoggerFactory.getLogger(OidcClient.class);
    private static final Duration TRANSACTION_TTL = Duration.ofMinutes(10);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecurityProperties props;
    private final JwtEncoder transactions;
    private final JwtDecoder transactionReader;
    private final JsonMapper json = JsonMapper.builder().build();
    private volatile @Nullable Provider provider;

    public OidcClient(SecurityProperties props) {
        this.props = props;
        // Its own key, so that a transaction can never pass as a session token.
        SecretKey key =
                new SecretKeySpec(
                        Hashing.sha256("sso-transaction|" + props.jwtSecret())
                                .getBytes(StandardCharsets.UTF_8),
                        "HmacSHA256");
        this.transactions = NimbusJwtEncoder.withSecretKey(key).build();
        this.transactionReader =
                NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
    }

    private record Provider(
            String authorize, String token, boolean basicAuth, JwtDecoder idTokens) {}

    /**
     * Where to send the browser.
     *
     * @param authorizationUrl the provider's sign-in page
     * @param state value the provider returns; the browser must compare it
     * @param transaction hand it back with the code
     */
    public record Start(String authorizationUrl, String state, String transaction) {}

    /** The name of the provider, or null when browser sign-in is not set up. */
    @Nullable String providerName() {
        SecurityProperties.Oidc client = props.ssoClient();
        return client == null ? null : client.resolvedName();
    }

    private SecurityProperties.Oidc client() {
        SecurityProperties.Oidc client = props.ssoClient();
        if (client == null) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "单点登录未启用");
        }
        return client;
    }

    Start start(String redirectUri) {
        SecurityProperties.Oidc client = client();
        checkRedirect(redirectUri);
        Provider p = provider();
        String state = random();
        String nonce = random();
        String verifier = random();
        Instant now = Instant.now();
        JwtClaimsSet claims =
                JwtClaimsSet.builder()
                        .issuedAt(now)
                        .expiresAt(now.plus(TRANSACTION_TTL))
                        .claim("state", state)
                        .claim("nonce", nonce)
                        .claim("verifier", verifier)
                        .claim("redirect", redirectUri)
                        .build();
        String transaction =
                transactions
                        .encode(
                                JwtEncoderParameters.from(
                                        JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                        .getTokenValue();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", String.valueOf(client.clientId()));
        query.put("redirect_uri", redirectUri);
        query.put("scope", client.resolvedScopes());
        query.put("state", state);
        query.put("nonce", nonce);
        query.put("code_challenge", challenge(verifier));
        query.put("code_challenge_method", "S256");
        String separator = p.authorize().contains("?") ? "&" : "?";
        return new Start(p.authorize() + separator + form(query), state, transaction);
    }

    /** Exchanges the code and returns the verified ID token. */
    Jwt finish(String code, String state, String transaction) {
        SecurityProperties.Oidc client = client();
        Jwt started;
        try {
            started = transactionReader.decode(transaction);
        } catch (JwtException e) {
            throw refused("登录请求已过期，请重新登录");
        }
        if (!same(started.getClaimAsString("state"), state)) {
            throw refused("登录请求不匹配，请重新登录");
        }
        Provider p = provider();
        String idToken = exchange(p, client, code, started);
        try {
            Jwt jwt = p.idTokens().decode(idToken);
            if (!same(started.getClaimAsString("nonce"), jwt.getClaimAsString("nonce"))) {
                throw refused("登录请求不匹配，请重新登录");
            }
            String subject = jwt.getSubject();
            if (subject == null || subject.isBlank()) {
                throw refused("单点登录未返回用户标识");
            }
            return jwt;
        } catch (JwtException e) {
            LOG.warn("The identity provider's ID token was refused: {}", e.getMessage());
            throw refused("单点登录验证未通过，请联系管理员");
        }
    }

    private String exchange(Provider p, SecurityProperties.Oidc client, String code, Jwt started) {
        String id = String.valueOf(client.clientId());
        String secret = client.clientSecret();
        Map<String, String> body = new LinkedHashMap<>();
        body.put("grant_type", "authorization_code");
        body.put("code", code);
        body.put("redirect_uri", String.valueOf(started.getClaimAsString("redirect")));
        body.put("code_verifier", String.valueOf(started.getClaimAsString("verifier")));
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create(p.token()))
                        .timeout(TIMEOUT)
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/x-www-form-urlencoded");
        if (secret != null && !secret.isBlank() && p.basicAuth()) {
            String pair = encode(id) + ":" + encode(secret);
            request.header(
                    "Authorization",
                    "Basic "
                            + Base64.getEncoder()
                                    .encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
        } else {
            body.put("client_id", id);
            if (secret != null && !secret.isBlank()) {
                body.put("client_secret", secret);
            }
        }
        HttpResponse<String> response =
                send(request.POST(HttpRequest.BodyPublishers.ofString(form(body))).build());
        JsonNode reply = parse(response.body());
        if (response.statusCode() != 200) {
            LOG.warn(
                    "The identity provider refused the code: HTTP {} {}",
                    response.statusCode(),
                    reply.path("error").asString(""));
            if (response.statusCode() >= 500) {
                throw unavailable();
            }
            throw refused("单点登录未通过，请重新登录");
        }
        String token = reply.path("id_token").asString("");
        if (token.isEmpty()) {
            LOG.warn("The identity provider returned no ID token");
            throw refused("单点登录未返回身份信息，请联系管理员");
        }
        return token;
    }

    private Provider provider() {
        Provider known = provider;
        if (known != null) {
            return known;
        }
        String issuer = String.valueOf(props.issuerUri()).trim();
        String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
        HttpResponse<String> response =
                send(
                        HttpRequest.newBuilder(
                                        URI.create(base + "/.well-known/openid-configuration"))
                                .timeout(TIMEOUT)
                                .header("Accept", "application/json")
                                .build());
        JsonNode meta = parse(response.body());
        String authorize = meta.path("authorization_endpoint").asString("");
        String token = meta.path("token_endpoint").asString("");
        String keys = meta.path("jwks_uri").asString("");
        if (response.statusCode() != 200
                || !issuer.equals(meta.path("issuer").asString(""))
                || authorize.isEmpty()
                || token.isEmpty()
                || keys.isEmpty()) {
            LOG.error(
                    "Unusable OIDC configuration from {}: HTTP {}", issuer, response.statusCode());
            throw unavailable();
        }
        List<String> methods = strings(meta.path("token_endpoint_auth_methods_supported"));
        Provider found =
                new Provider(
                        authorize,
                        token,
                        methods.isEmpty() || methods.contains("client_secret_basic"),
                        idTokens(
                                issuer,
                                keys,
                                strings(meta.path("id_token_signing_alg_values_supported"))));
        provider = found;
        return found;
    }

    private JwtDecoder idTokens(String issuer, String keys, List<String> algorithms) {
        String id = String.valueOf(client().clientId());
        NimbusJwtDecoder decoder =
                NimbusJwtDecoder.withJwkSetUri(keys)
                        .jwsAlgorithms(accepted -> {
                            for (String name : algorithms) {
                                // Unsigned and shared-secret algorithms are not in this list and
                                // stay refused.
                                SignatureAlgorithm algorithm = SignatureAlgorithm.from(name);
                                if (algorithm != null) {
                                    accepted.add(algorithm);
                                }
                            }
                            if (accepted.isEmpty()) {
                                accepted.add(SignatureAlgorithm.RS256);
                            }
                        })
                        .build();
        OAuth2TokenValidator<Jwt> client =
                jwt -> {
                    List<String> audience = jwt.getAudience();
                    String party = jwt.getClaimAsString("azp");
                    boolean forUs =
                            audience != null
                                    && audience.contains(id)
                                    && (party == null || party.equals(id));
                    return forUs
                            ? OAuth2TokenValidatorResult.success()
                            : OAuth2TokenValidatorResult.failure(
                                    new OAuth2Error(
                                            "invalid_token",
                                            "The ID token is for another client",
                                            null));
                };
        decoder.setJwtValidator(
                new DelegatingOAuth2TokenValidator<>(
                        JwtValidators.createDefaultWithIssuer(issuer), client));
        return decoder;
    }

    private HttpResponse<String> send(HttpRequest request) {
        // One client per call: sign-ins are rare, and platforms without them keep no threads for
        // it.
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            LOG.error(
                    "The identity provider cannot be reached: {}", String.valueOf(e.getMessage()));
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private JsonNode parse(String body) {
        try {
            return json.readTree(body);
        } catch (JacksonException e) {
            return json.createObjectNode();
        }
    }

    private static List<String> strings(JsonNode node) {
        List<String> out = new ArrayList<>();
        node.forEach(n -> out.add(n.asString("")));
        return out;
    }

    private static void checkRedirect(String uri) {
        try {
            URI parsed = URI.create(uri);
            boolean web = "https".equals(parsed.getScheme()) || "http".equals(parsed.getScheme());
            if (web
                    && parsed.getHost() != null
                    && parsed.getRawUserInfo() == null
                    && parsed.getRawQuery() == null
                    && parsed.getRawFragment() == null) {
                return;
            }
        } catch (IllegalArgumentException e) {
            LOG.debug("Malformed redirect address", e);
        }
        throw new BiException(ErrorCode.INVALID_REQUEST, "回调地址不正确");
    }

    private static BiException refused(String message) {
        return new BiException(ErrorCode.UNAUTHORIZED, message);
    }

    private static BiException unavailable() {
        return new BiException(ErrorCode.INTERNAL, "单点登录服务暂时不可用，请稍后再试");
    }

    private static boolean same(@Nullable String a, @Nullable String b) {
        return a != null
                && b != null
                && MessageDigest.isEqual(
                        a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String form(Map<String, String> values) {
        return values.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

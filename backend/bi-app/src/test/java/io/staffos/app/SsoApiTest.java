package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/** Browser sign-in against a stand-in identity provider on the loopback address. */
@DirtiesContext
class SsoApiTest extends ApiTestSupport {
    private static final String REDIRECT = "http://localhost:18080/";
    private static final String CLIENT = "bi-web";
    private static HttpServer server;
    private static String issuer;
    private static RSAKey key;

    /** Claims of the next ID token, and what the token endpoint last received. */
    private static final Map<String, Object> CLAIMS = new HashMap<>();

    private static volatile Map<String, String> received = Map.of();
    private static volatile String authorization = "";
    private static volatile RSAKey signer;

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) throws Exception {
        key = new RSAKeyGenerator(2048).keyID("k1").generate();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + server.getAddress().getPort() + "/realms/demo";
        server.createContext(
                "/realms/demo/.well-known/openid-configuration",
                x ->
                        reply(
                                x,
                                200,
                                q(
                                        "{'issuer':'"
                                                + issuer
                                                + "','authorization_endpoint':'"
                                                + issuer
                                                + "/auth','token_endpoint':'"
                                                + issuer
                                                + "/token','jwks_uri':'"
                                                + issuer
                                                + "/keys','subject_types_supported':['public'],"
                                                + "'response_types_supported':['code'],"
                                                + "'id_token_signing_alg_values_supported':['RS256','HS256']}")));
        server.createContext(
                "/realms/demo/keys", x -> reply(x, 200, new JWKSet(key.toPublicJWK()).toString()));
        server.createContext("/realms/demo/token", SsoApiTest::exchange);
        server.start();
        registry.add("bi.security.issuer-uri", () -> issuer);
        registry.add("bi.security.oidc.client-id", () -> CLIENT);
        registry.add("bi.security.oidc.client-secret", () -> "fixture-only");
        registry.add("bi.security.oidc.name", () -> "企业账号");
        registry.add("bi.security.oidc.groups-claim", () -> "groups");
        registry.add(
                "spring.datasource.url",
                () ->
                        "jdbc:h2:mem:platform-sso;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @BeforeEach
    void person() {
        signer = key;
        CLAIMS.clear();
        CLAIMS.put("sub", "li.na");
        CLAIMS.put("name", "李娜");
        CLAIMS.put("email", "li.na@example.com");
        CLAIMS.put("roles", List.of("analyst"));
        CLAIMS.put("attrs", Map.of("area", List.of("华东")));
        CLAIMS.put("clearance", 1);
    }

    private static void reply(HttpExchange x, int status, String body) throws IOException {
        try (x) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(status, bytes.length);
            x.getResponseBody().write(bytes);
        }
    }

    private static void exchange(HttpExchange x) throws IOException {
        received = form(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        authorization = String.valueOf(x.getRequestHeaders().getFirst("Authorization"));
        if (!"good-code".equals(received.get("code"))) {
            reply(x, 400, q("{'error':'invalid_grant'}"));
            return;
        }
        try {
            reply(
                    x,
                    200,
                    "{\"access_token\":\"opaque\",\"id_token\":\"" + sign(CLAIMS, signer) + "\"}");
        } catch (com.nimbusds.jose.JOSEException e) {
            throw new IOException(e);
        }
    }

    private static String sign(Map<String, Object> claims, RSAKey with)
            throws com.nimbusds.jose.JOSEException {
        JWTClaimsSet.Builder set =
                new JWTClaimsSet.Builder()
                        .issuer(issuer)
                        .audience(CLIENT)
                        .issueTime(new Date())
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)));
        claims.forEach(set::claim);
        SignedJWT jwt =
                new SignedJWT(
                        new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(), set.build());
        jwt.sign(new RSASSASigner(with));
        return jwt.serialize();
    }

    private static Map<String, String> form(String text) {
        Map<String, String> out = new HashMap<>();
        for (String pair : text.split("&")) {
            int eq = pair.indexOf('=');
            out.put(
                    URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    private String start() throws Exception {
        return body(
                post("/api/v1/auth/sso/start")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"redirectUri\":\"" + REDIRECT + "\"}"));
    }

    private static Map<String, String> authorizeQuery(String started) {
        String url = JsonPath.read(started, "$.authorizationUrl");
        assertThat(url).startsWith(issuer + "/auth?");
        return form(URI.create(url).getRawQuery());
    }

    private ResultActions finish(String started, String code, String state) throws Exception {
        return mvc.perform(
                post("/api/v1/auth/sso/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                "{\"code\":\""
                                        + code
                                        + "\",\"state\":\""
                                        + state
                                        + "\",\"transaction\":\""
                                        + JsonPath.<String>read(started, "$.transaction")
                                        + "\"}"));
    }

    /** Runs the whole sign-in; the provider answers with the nonce it was given. */
    private ResultActions signIn() throws Exception {
        String started = start();
        CLAIMS.putIfAbsent("nonce", authorizeQuery(started).get("nonce"));
        return finish(started, "good-code", JsonPath.read(started, "$.state"));
    }

    @Test
    void theCompanyAccountSignsInWithItsOwnPermissions() throws Exception {
        mvc.perform(get("/api/v1/auth/options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.password").value(true))
                .andExpect(jsonPath("$.sso").value("企业账号"));

        String started = start();
        Map<String, String> asked = authorizeQuery(started);
        assertThat(asked)
                .containsEntry("response_type", "code")
                .containsEntry("client_id", CLIENT)
                .containsEntry("redirect_uri", REDIRECT)
                .containsEntry("scope", "openid profile email")
                .containsEntry("code_challenge_method", "S256")
                .containsEntry("state", JsonPath.read(started, "$.state"));
        CLAIMS.put("nonce", asked.get("nonce"));
        String session =
                finish(started, "good-code", asked.get("state"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.displayName").value("李娜"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        byte[] digest =
                MessageDigest.getInstance("SHA-256")
                        .digest(received.get("code_verifier").getBytes(StandardCharsets.US_ASCII));
        assertThat(Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
                .isEqualTo(asked.get("code_challenge"));
        assertThat(authorization)
                .isEqualTo(
                        "Basic "
                                + Base64.getEncoder()
                                        .encodeToString(
                                                "bi-web:fixture-only"
                                                        .getBytes(StandardCharsets.UTF_8)));

        String token = JsonPath.read(session, "$.token");
        mvc.perform(as(get("/api/v1/auth/me"), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("li.na"))
                .andExpect(jsonPath("$.tenant").value("t1"))
                .andExpect(jsonPath("$.roles[0]").value("analyst"))
                .andExpect(jsonPath("$.authMode").value("oidc"));
        mvc.perform(
                        json(
                                post("/api/v1/auth/password"),
                                token,
                                q("{'currentPassword':'x','newPassword':'Another-2026'}")))
                .andExpect(status().isForbidden());
    }

    @Test
    void companyGroupsApplyFromTheSignInThatNamesThem() throws Exception {
        String admin =
                JsonPath.read(
                        body(
                                post("/api/v1/auth/login")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                q(
                                                        "{'username':'admin','password':'Admin@123456'}"))),
                        "$.token");
        String group =
                JsonPath.read(
                        body(
                                json(
                                        post("/api/v1/permissions/groups"),
                                        admin,
                                        q(
                                                "{'name':'华南同步','members':[],'attrs':{'area':['华南']},"
                                                    + "'externalGroups':['/销售/华南']}"))),
                        "$.id");
        CLAIMS.put("groups", List.of("/全员", "/销售/华南", 7));
        String token = signedIn();
        assertThat(areas(token)).containsExactlyInAnyOrder("华东", "华南");
        String users = body(as(get("/api/v1/permissions/users"), admin));
        assertThat(
                        JsonPath.<List<List<String>>>read(users, "$[?(@.userId == 'li.na')].synced")
                                .get(0))
                .containsExactly(group);

        // 只有一个用户组时有的身份系统给出文本；令牌里没有该声明时按不在任何组处理
        CLAIMS.remove("nonce");
        CLAIMS.put("groups", "/销售/华南");
        assertThat(areas(signedIn())).contains("华南");
        CLAIMS.remove("nonce");
        CLAIMS.remove("groups");
        signedIn();
        assertThat(areas(token)).containsExactly("华东");
    }

    private String signedIn() throws Exception {
        return JsonPath.read(
                signIn().andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "$.token");
    }

    /** 用同一个会话实际取数看到的大区。 */
    private List<String> areas(String token) throws Exception {
        return JsonPath.read(
                body(
                        json(
                                post("/api/v1/query"),
                                token,
                                q(
                                        "{'version':'semq/v1','metrics':['order_cnt'],'dimensions':['area'],"
                                            + "'time':{'range':{'relative':'last_week'}},'options':{'cache':'bypass'}}"))),
                "$.rows[*].area");
    }

    @Test
    void forgedOrMismatchedAnswersAreRefused() throws Exception {
        String started = start();
        String state = JsonPath.read(started, "$.state");
        CLAIMS.put("nonce", authorizeQuery(started).get("nonce"));
        finish(started, "good-code", "another-state").andExpect(status().isUnauthorized());
        finish(started, "bad-code", state).andExpect(status().isUnauthorized());

        CLAIMS.put("nonce", "another-nonce");
        signIn().andExpect(status().isUnauthorized());

        person();
        CLAIMS.put("aud", "another-client");
        signIn().andExpect(status().isUnauthorized());

        person();
        CLAIMS.put("aud", List.of(CLIENT, "another-client"));
        CLAIMS.put("azp", "another-client");
        signIn().andExpect(status().isUnauthorized());

        person();
        CLAIMS.put("iss", "http://elsewhere.example");
        signIn().andExpect(status().isUnauthorized());

        person();
        CLAIMS.put("iat", Date.from(Instant.now().minusSeconds(900)));
        CLAIMS.put("exp", Date.from(Instant.now().minusSeconds(600)));
        signIn().andExpect(status().isUnauthorized());

        person();
        signer = new RSAKeyGenerator(2048).keyID("k1").generate();
        signIn().andExpect(status().isUnauthorized());

        person();
        signIn().andExpect(status().isOk());
    }

    @Test
    void aNameTakenByABuiltInAccountCannotSignIn() throws Exception {
        CLAIMS.put("sub", "admin");
        signIn().andExpect(status().isConflict());
    }

    @Test
    void builtInAccountsAndProviderTokensWorkSideBySide() throws Exception {
        String local =
                body(
                        post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(q("{'username':'admin','password':'Admin@123456'}")));
        mvc.perform(as(get("/api/v1/auth/me"), JsonPath.read(local, "$.token")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authMode").value("local"));

        mvc.perform(as(get("/api/v1/auth/me"), sign(CLAIMS, key)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("li.na"))
                .andExpect(jsonPath("$.authMode").value("jwt"));

        // With a provider configured, only sessions the platform itself issued may use its own key.
        mvc.perform(as(get("/api/v1/auth/me"), token("ada"))).andExpect(status().isUnauthorized());
        mvc.perform(as(get("/api/v1/auth/me"), JsonPath.<String>read(start(), "$.transaction")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void onlyPlainWebAddressesAreAcceptedForTheReturn() throws Exception {
        for (String bad : List.of("javascript:alert(1)", "/relative", "https://a.example/?x=1")) {
            mvc.perform(
                            post("/api/v1/auth/sso/start")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"redirectUri\":\"" + bad + "\"}"))
                    .andExpect(status().isBadRequest());
        }
    }
}

package io.staffos.governance.security;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.directory.ExternalGroups;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.governance.audit.AuditSink;
import io.staffos.governance.security.AuthController.LoginResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** How people can sign in, and browser sign-in through the company's identity provider. */
@RestController
@RequestMapping("/api/v1/auth")
public class SsoController {
    private static final Logger LOG = LoggerFactory.getLogger(SsoController.class);
    private static final int MAX_USER_ID = 128;
    private static final int MAX_GROUPS = 1000;

    private final SecurityProperties props;
    private final OidcClient oidc;
    private final SessionTokens tokens;
    private final LoginGuard guard;
    private final ObjectProvider<LocalAccountStore> accounts;
    private final ObjectProvider<UserDirectory> directory;
    private final ObjectProvider<ExternalGroups> groups;
    private final ObjectProvider<AuditSink> audit;
    private final Clock clock;

    public SsoController(
            SecurityProperties props,
            OidcClient oidc,
            SessionTokens tokens,
            LoginGuard guard,
            ObjectProvider<LocalAccountStore> accounts,
            ObjectProvider<UserDirectory> directory,
            ObjectProvider<ExternalGroups> groups,
            ObjectProvider<AuditSink> audit,
            ObjectProvider<Clock> clock) {
        this.props = props;
        this.oidc = oidc;
        this.tokens = tokens;
        this.guard = guard;
        this.accounts = accounts;
        this.directory = directory;
        this.groups = groups;
        this.audit = audit;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /**
     * What the sign-in page offers.
     *
     * @param password whether built-in accounts can sign in
     * @param sso name on the single sign-on button, or null when there is none
     */
    public record SignInOptions(boolean password, @Nullable String sso) {}

    /** The page the provider should return to. */
    public record SsoStartRequest(@NotBlank @Size(max = 500) String redirectUri) {}

    /** What the provider returned, with the transaction from the start. */
    public record SsoTokenRequest(
            @NotBlank @Size(max = 4096) String code,
            @NotBlank @Size(max = 200) String state,
            @NotBlank @Size(max = 4096) String transaction) {}

    @GetMapping("/options")
    public SignInOptions options() {
        return new SignInOptions(
                props.localAuthEnabled() && accounts.getIfAvailable() != null, oidc.providerName());
    }

    @PostMapping("/sso/start")
    public OidcClient.Start start(@Valid @RequestBody SsoStartRequest req) {
        return oidc.start(req.redirectUri());
    }

    @PostMapping("/sso/token")
    public LoginResponse token(
            @Valid @RequestBody SsoTokenRequest req, HttpServletRequest request) {
        long start = System.nanoTime();
        LoginGuard.Attempt attempt = guard.callback(request);
        Jwt id = oidc.finish(req.code(), req.state(), req.transaction());
        guard.succeeded(attempt);
        SecurityProperties.Oidc client = props.ssoClient();
        Scope scope =
                JwtScopeConverter.scope(
                        id, client == null ? LocalAccountStore.TENANT : client.resolvedTenant());
        if (scope.userId().length() > MAX_USER_ID) {
            throw new BiException(ErrorCode.UNAUTHORIZED, "单点登录返回的用户标识过长，请联系管理员");
        }
        LocalAccountStore store = accounts.getIfAvailable();
        if (store != null && store.findByUsername(scope.tenant(), scope.userId()).isPresent()) {
            // Both would be the same user to the rest of the platform, with each other's data.
            record(scope, "CONFLICT", start);
            throw new BiException(ErrorCode.CONFLICT, "该用户标识与内置账号重名，请联系管理员处理");
        }
        String name = first(id.getClaimAsString("name"), id.getClaimAsString("preferred_username"));
        String email =
                "false".equals(String.valueOf(id.getClaims().get("email_verified")))
                        ? null
                        : id.getClaimAsString("email");
        String shown = name == null ? scope.userId() : name;
        directory.ifAvailable(d -> d.record(new UserProfile(scope, shown, email, clock.instant())));
        groups.ifAvailable(
                g -> g.record(scope.tenant(), scope.userId(), companyGroups(id, client)));
        record(scope, "ok", start);
        return new LoginResponse(
                tokens.oidc(scope, shown, email),
                scope.userId(),
                shown,
                email,
                scope.roles(),
                scope.clearance(),
                false);
    }

    /** 没有配置或令牌里没有该声明时为空，此前同步的用户组随之失效。 */
    private static Set<String> companyGroups(Jwt id, SecurityProperties.@Nullable Oidc client) {
        String claim = client == null ? null : client.groupsClaim();
        if (claim == null || claim.isBlank()) {
            return Set.of();
        }
        Object raw = id.getClaims().get(claim.strip());
        if (raw == null) {
            LOG.warn(
                    "The ID token has no {} claim; the user is treated as being in no group",
                    claim);
            return Set.of();
        }
        Collection<?> listed = raw instanceof Collection<?> c ? c : List.of(raw);
        Set<String> out = new LinkedHashSet<>();
        for (Object name : listed) {
            if (name instanceof String s && !s.isBlank() && out.size() < MAX_GROUPS) {
                out.add(s.strip());
            }
        }
        if (listed.size() > MAX_GROUPS) {
            LOG.warn("The ID token lists {} groups; only {} are used", listed.size(), MAX_GROUPS);
        }
        return out;
    }

    private static @Nullable String first(@Nullable String a, @Nullable String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return b == null || b.isBlank() ? null : b;
    }

    private void record(Scope scope, String outcome, long start) {
        audit.ifAvailable(sink ->
                sink.record(
                        new AuditRecord(
                                clock.instant(),
                                scope.tenant(),
                                scope.userId(),
                                "auth.sso",
                                scope.userId(),
                                outcome,
                                (System.nanoTime() - start) / 1_000_000L)));
    }
}

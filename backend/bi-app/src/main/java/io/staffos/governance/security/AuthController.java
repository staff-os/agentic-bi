package io.staffos.governance.security;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.governance.audit.AuditSink;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authentication endpoints: current user profile, password login and password updates. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final String DEFAULT_TENANT = LocalAccountStore.TENANT;
    private static final int MAX_AUDIT_USER = 128;

    private final @Nullable SecurityProperties props;
    private final @Nullable SessionTokens tokens;
    private final @Nullable LoginGuard guard;
    private final @Nullable ObjectProvider<LocalAccountStore> accounts;
    private final PasswordEncoder passwords;

    /** Checked when an account does not exist, so the answer takes as long as for one that does. */
    private final @Nullable String dummyHash;

    private final @Nullable ObjectProvider<UserDirectory> directory;
    private final @Nullable ObjectProvider<AuditSink> audit;
    private final Clock clock;

    /** Minimal constructor for unit tests exercising {@link #me()} without Spring wiring. */
    public AuthController() {
        this.props = null;
        this.tokens = null;
        this.guard = null;
        this.accounts = null;
        this.passwords = new BCryptPasswordEncoder();
        this.dummyHash = null;
        this.directory = null;
        this.audit = null;
        this.clock = Clock.systemUTC();
    }

    @Autowired
    public AuthController(
            SecurityProperties props,
            SessionTokens tokens,
            LoginGuard guard,
            ObjectProvider<LocalAccountStore> accounts,
            ObjectProvider<PasswordEncoder> passwords,
            ObjectProvider<UserDirectory> directory,
            ObjectProvider<AuditSink> audit,
            ObjectProvider<Clock> clock) {
        this.props = props;
        this.tokens = tokens;
        this.guard = guard;
        this.accounts = accounts;
        this.passwords = passwords.getIfAvailable(BCryptPasswordEncoder::new);
        this.dummyHash = this.passwords.encode(PasswordRules.temporary());
        this.directory = directory;
        this.audit = audit;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /**
     * Current signed-in user summary.
     *
     * @param userId stable user identifier
     * @param displayName human-readable name
     * @param email user email, if available
     * @param tenant tenant identifier
     * @param roles effective BI roles
     * @param clearance effective clearance level (0-3)
     * @param authMode how the user signed in: {@code local} (built-in account), {@code oidc} (single
     *     sign-on), {@code staffos} or {@code jwt} (a token issued elsewhere)
     * @param mustChangePassword whether the account may do nothing but replace its temporary password
     */
    public record Me(
            String userId,
            String displayName,
            @Nullable String email,
            String tenant,
            Set<String> roles,
            int clearance,
            String authMode,
            boolean mustChangePassword) {}

    /** Username and password login request. */
    public record LoginRequest(
            @NotBlank(message = "请输入账号") String username,
            @NotBlank(message = "请输入密码") String password) {}

    /** A new session: a signed JWT and basic profile. */
    public record LoginResponse(
            String token,
            String userId,
            String displayName,
            @Nullable String email,
            Set<String> roles,
            int clearance,
            boolean mustChangePassword) {}

    /** Password change request for the currently signed-in local user. */
    public record ChangePasswordRequest(
            @NotBlank(message = "请输入当前密码") String currentPassword,
            @NotBlank(message = "请输入新密码") String newPassword) {}

    @GetMapping("/me")
    public Me me() {
        ScopeAuthentication auth = requireAuth();
        Scope scope = auth.scope();
        return new Me(
                scope.userId(),
                auth.displayName(),
                auth.email(),
                scope.tenant(),
                scope.roles(),
                scope.clearance(),
                auth.mode(),
                auth.passwordChangeRequired());
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest request) {
        long start = System.nanoTime();
        if (props == null || !props.localAuthEnabled() || tokens == null || guard == null) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "本地账号密码登录未启用");
        }
        LocalAccountStore store = store();
        String username = req.username().trim().toLowerCase(Locale.ROOT);
        LoginGuard.Attempt attempt;
        try {
            attempt = guard.signIn(DEFAULT_TENANT, username, request);
        } catch (BiException e) {
            recordAudit(DEFAULT_TENANT, username, "auth.login", e.code().name(), start);
            throw e;
        }
        LocalAccount account = store.findByUsername(DEFAULT_TENANT, username).orElse(null);
        boolean valid =
                passwords.matches(
                        req.password(), account == null ? dummyHash : account.passwordHash());
        if (!valid || account == null || !account.enabled()) {
            recordAudit(DEFAULT_TENANT, username, "auth.login", "UNAUTHORIZED", start);
            throw new BiException(ErrorCode.UNAUTHORIZED, "账号或密码错误");
        }
        guard.succeeded(attempt);

        Instant now = clock.instant();
        Scope scope = account.scope();
        store.recordLogin(scope.tenant(), scope.userId(), now);
        UserDirectory dir = directory == null ? null : directory.getIfAvailable();
        if (dir != null) {
            dir.record(new UserProfile(scope, account.displayName(), account.email(), now));
        }
        recordAudit(scope.tenant(), scope.userId(), "auth.login", "ok", start);
        return session(tokens, account);
    }

    /** Changes the caller's password; every other session ends and this one goes on as returned. */
    @PostMapping("/password")
    public LoginResponse changePassword(@Valid @RequestBody ChangePasswordRequest req) {
        long start = System.nanoTime();
        ScopeAuthentication auth = requireAuth();
        if (tokens == null || guard == null || !SessionTokens.LOCAL.equals(auth.mode())) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "当前登录方式不支持在这里修改密码");
        }
        Scope scope = auth.identity();
        LocalAccountStore store = store();
        LocalAccount account =
                store.findByUsername(scope.tenant(), scope.userId())
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "账号不存在"));
        PasswordRules.check(account.username(), req.newPassword());
        LoginGuard.Attempt attempt = guard.confirm(scope.tenant(), scope.userId());
        if (!passwords.matches(req.currentPassword(), account.passwordHash())) {
            recordAudit(
                    scope.tenant(),
                    scope.userId(),
                    "auth.password.change",
                    "INVALID_REQUEST",
                    start);
            throw new BiException(ErrorCode.INVALID_REQUEST, "当前密码不正确");
        }
        guard.succeeded(attempt);
        if (passwords.matches(req.newPassword(), account.passwordHash())) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "新密码不能与当前密码相同");
        }
        String hash = passwords.encode(req.newPassword());
        if (hash == null || !store.changePassword(account, hash, clock.instant())) {
            throw new BiException(ErrorCode.CONFLICT, "账号刚刚被修改，请重新登录后再试");
        }
        recordAudit(scope.tenant(), scope.userId(), "auth.password.change", "ok", start);
        return session(tokens, account.withPassword(hash, false));
    }

    private LocalAccountStore store() {
        LocalAccountStore store = accounts == null ? null : accounts.getIfAvailable();
        if (store == null) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "本地账号存储未配置");
        }
        return store;
    }

    private static LoginResponse session(SessionTokens tokens, LocalAccount account) {
        Scope scope = account.scope();
        return new LoginResponse(
                tokens.local(account),
                scope.userId(),
                account.displayName(),
                account.email(),
                scope.roles(),
                scope.clearance(),
                account.mustChangePassword());
    }

    private static ScopeAuthentication requireAuth() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (!(a instanceof ScopeAuthentication auth)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "Not signed in");
        }
        return auth;
    }

    private void recordAudit(
            String tenant, String user, String action, String outcome, long startNanos) {
        AuditSink sink = audit == null ? null : audit.getIfAvailable();
        if (sink == null) {
            return;
        }
        long millis = (System.nanoTime() - startNanos) / 1_000_000L;
        String who = user.length() > MAX_AUDIT_USER ? user.substring(0, MAX_AUDIT_USER) : user;
        sink.record(new AuditRecord(clock.instant(), tenant, who, action, who, outcome, millis));
    }
}

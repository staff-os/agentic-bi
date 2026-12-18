package io.staffos.governance.security;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.governance.audit.AuditSink;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Authentication endpoints: current user profile, password login and password updates. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
  private static final String DEFAULT_TENANT = "t1";
  private static final Duration TOKEN_TTL = Duration.ofHours(8);

  /** Dummy BCrypt hash used when an account does not exist so timing stays uniform. */
  private static final String DUMMY_HASH =
      "$2a$10$7EqJtq98hPqEX7fNZaFWoOHi6J9qT5m2M8V9C7g9T6x4h2s7qX9aK";

  private final @Nullable SecurityProperties props;
  private final @Nullable JwtEncoder encoder;
  private final @Nullable ObjectProvider<LocalAccountStore> accounts;
  private final PasswordEncoder passwords;
  private final @Nullable ObjectProvider<UserDirectory> directory;
  private final @Nullable ObjectProvider<AuditSink> audit;
  private final Clock clock;

  /** Minimal constructor for unit tests exercising {@link #me()} without Spring wiring. */
  public AuthController() {
    this.props = null;
    this.encoder = null;
    this.accounts = null;
    this.passwords = new BCryptPasswordEncoder();
    this.directory = null;
    this.audit = null;
    this.clock = Clock.systemUTC();
  }

  @Autowired
  public AuthController(
      SecurityProperties props,
      ObjectProvider<LocalAccountStore> accounts,
      ObjectProvider<PasswordEncoder> passwords,
      ObjectProvider<UserDirectory> directory,
      ObjectProvider<AuditSink> audit,
      ObjectProvider<Clock> clock) {
    this.props = props;
    this.encoder = NimbusJwtEncoder.withSecretKey(SecurityConfig.key(props)).build();
    this.accounts = accounts;
    this.passwords = passwords.getIfAvailable(BCryptPasswordEncoder::new);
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
   * @param authMode authentication source ({@code staffos} or {@code jwt})
   */
  public record Me(
      String userId,
      String displayName,
      @Nullable String email,
      String tenant,
      Set<String> roles,
      int clearance,
      String authMode) {}

  /** Username and password login request. */
  public record LoginRequest(
      @NotBlank(message = "请输入账号") String username, @NotBlank(message = "请输入密码") String password) {}

  /** Successful login response containing a signed JWT and basic profile. */
  public record LoginResponse(
      String token,
      String userId,
      String displayName,
      @Nullable String email,
      Set<String> roles,
      int clearance) {}

  /** Password change request for the currently signed-in local user. */
  public record ChangePasswordRequest(
      @NotBlank(message = "请输入当前密码") String currentPassword,
      @NotBlank(message = "请输入新密码") @Size(min = 8, max = 128, message = "新密码长度需在 8 到 128 位之间")
          String newPassword) {}

  @GetMapping("/me")
  public Me me() {
    ScopeAuthentication auth = requireAuth();
    Scope scope = auth.scope();
    String cred = String.valueOf(auth.getCredentials());
    String mode = cred.startsWith("staffos:") ? "staffos" : "jwt";
    return new Me(
        scope.userId(),
        auth.displayName(),
        auth.email(),
        scope.tenant(),
        scope.roles(),
        scope.clearance(),
        mode);
  }

  @PostMapping("/login")
  public LoginResponse login(@Valid @RequestBody LoginRequest req) {
    long start = System.nanoTime();
    if (props == null || !props.localAuthEnabled() || encoder == null) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "本地账号密码登录未启用");
    }
    LocalAccountStore store = accounts == null ? null : accounts.getIfAvailable();
    if (store == null) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "本地账号存储未配置");
    }
    String username = req.username().trim().toLowerCase(Locale.ROOT);
    LocalAccount account = store.findByUsername(DEFAULT_TENANT, username).orElse(null);
    boolean valid;
    if (account == null) {
      passwords.matches(req.password(), DUMMY_HASH);
      valid = false;
    } else {
      valid = passwords.matches(req.password(), account.passwordHash()) && account.enabled();
    }
    if (!valid || account == null) {
      recordAudit(DEFAULT_TENANT, username, "auth.login", username, "UNAUTHORIZED", start);
      throw new BiException(ErrorCode.UNAUTHORIZED, "账号或密码错误");
    }

    Instant issuedAt = Instant.now();
    Instant now = clock.instant();
    Scope scope = account.scope();
    JwtClaimsSet.Builder claims =
        JwtClaimsSet.builder()
            .subject(scope.userId())
            .issuedAt(issuedAt)
            .expiresAt(issuedAt.plus(TOKEN_TTL))
            .claim("tenant", scope.tenant())
            .claim("workspace", scope.workspace())
            .claim("name", account.displayName())
            .claim("roles", new ArrayList<>(scope.roles()))
            .claim("attrs", scope.attributes())
            .claim("clearance", scope.clearance());
    String email = account.email();
    if (email != null && !email.isBlank()) {
      claims.claim("email", email);
    }
    String token =
        encoder
            .encode(
                JwtEncoderParameters.from(
                    JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
            .getTokenValue();

    UserDirectory dir = directory == null ? null : directory.getIfAvailable();
    if (dir != null) {
      dir.record(new UserProfile(scope, account.displayName(), account.email(), now));
    }
    recordAudit(scope.tenant(), scope.userId(), "auth.login", scope.userId(), "ok", start);
    return new LoginResponse(
        token,
        scope.userId(),
        account.displayName(),
        account.email(),
        scope.roles(),
        scope.clearance());
  }

  @PostMapping("/password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void changePassword(@Valid @RequestBody ChangePasswordRequest req) {
    long start = System.nanoTime();
    ScopeAuthentication auth = requireAuth();
    Scope scope = auth.scope();
    LocalAccountStore store = accounts == null ? null : accounts.getIfAvailable();
    if (store == null) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "当前认证方式不支持修改本地密码");
    }
    LocalAccount account =
        store
            .findByUsername(scope.tenant(), scope.userId())
            .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "当前账号不支持修改本地密码"));
    if (!passwords.matches(req.currentPassword(), account.passwordHash())) {
      recordAudit(
          scope.tenant(),
          scope.userId(),
          "auth.password.change",
          scope.userId(),
          "UNAUTHORIZED",
          start);
      throw new BiException(ErrorCode.UNAUTHORIZED, "当前密码不正确");
    }
    String hash = passwords.encode(req.newPassword());
    if (hash == null || hash.isBlank()) {
      throw new BiException(ErrorCode.INTERNAL, "密码加密失败");
    }
    store.updatePassword(scope.tenant(), scope.userId(), hash, clock.instant());
    recordAudit(
        scope.tenant(), scope.userId(), "auth.password.change", scope.userId(), "ok", start);
  }

  private static ScopeAuthentication requireAuth() {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    if (!(a instanceof ScopeAuthentication auth)) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "Not signed in");
    }
    return auth;
  }

  private void recordAudit(
      String tenant, String user, String action, String target, String outcome, long startNanos) {
    AuditSink sink = audit == null ? null : audit.getIfAvailable();
    if (sink == null) {
      return;
    }
    long millis = (System.nanoTime() - startNanos) / 1_000_000L;
    sink.record(new AuditRecord(clock.instant(), tenant, user, action, target, outcome, millis));
  }
}

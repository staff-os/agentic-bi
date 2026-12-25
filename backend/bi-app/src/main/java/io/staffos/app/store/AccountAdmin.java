package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.AttemptStore;
import io.staffos.governance.security.LocalAccount;
import io.staffos.governance.security.LocalAccountStore;
import io.staffos.governance.security.LoginGuard;
import io.staffos.governance.security.PasswordRules;
import io.staffos.governance.security.SecurityProperties;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Managing the built-in accounts of a standalone deployment. Users who come from StaffOS or an
 * identity provider are managed there and never appear here.
 */
@Component
public class AccountAdmin {
    /** The roles the platform itself knows, from the narrowest to the widest. */
    private static final List<String> ROLES =
            List.of("viewer", "analyst", "sql_explorer", Scope.DATA_STEWARD, Scope.ADMIN);

    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._@-]{1,63}");
    private static final Pattern EMAIL =
            Pattern.compile("[^\\s@<>\",;]+@[^\\s@<>\",;]+\\.[^\\s@<>\",;]+");
    private static final int MAX_NAME = 64;
    private static final int MAX_EMAIL = 128;

    private final LocalAccountStore accounts;
    private final AttemptStore attempts;
    private final LoginGuard guard;
    private final UserDirectory directory;
    private final SemanticRepository semantics;
    private final PasswordEncoder passwords;
    private final SecurityProperties security;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public AccountAdmin(
            LocalAccountStore accounts,
            AttemptStore attempts,
            LoginGuard guard,
            UserDirectory directory,
            SemanticRepository semantics,
            PasswordEncoder passwords,
            SecurityProperties security,
            PlatformTransactionManager manager,
            Clock clock) {
        this.accounts = accounts;
        this.attempts = attempts;
        this.guard = guard;
        this.directory = directory;
        this.semantics = semantics;
        this.passwords = passwords;
        this.security = security;
        this.transaction = new TransactionTemplate(manager);
        this.clock = clock;
    }

    /**
     * An account as administrators see it.
     *
     * @param temporaryPassword whether the user has yet to choose a password
     * @param lockedUntil end of the lock after too many wrong passwords, if locked
     * @param self whether it is the caller's own account
     */
    public record AccountView(
            String username,
            String displayName,
            @Nullable String email,
            Set<String> roles,
            int clearance,
            boolean enabled,
            boolean temporaryPassword,
            @Nullable Instant lastLoginAt,
            @Nullable Instant lockedUntil,
            boolean self) {}

    /** What administrators set on an account. Row access is granted under data permissions. */
    public record AccountDraft(
            @Nullable String displayName,
            @Nullable String email,
            @Nullable List<String> roles,
            @Nullable Integer clearance) {}

    /** An account with its new temporary password, which is shown this once. */
    public record IssuedPassword(AccountView account, String password) {}

    public boolean canManage(Scope caller) {
        return caller.isAdmin()
                && security.localAuthEnabled()
                && LocalAccountStore.TENANT.equals(caller.tenant());
    }

    /** Roles that can be given: the platform's own, then those a business domain is limited to. */
    public List<String> roles() {
        Set<String> out = new LinkedHashSet<>(ROLES);
        semantics.current().domains().forEach(d -> out.addAll(d.visibleRoles()));
        return List.copyOf(out);
    }

    private void require(Scope caller) {
        if (!canManage(caller)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有平台管理员可以管理内置账号");
        }
    }

    public List<AccountView> list(Scope caller) {
        require(caller);
        Map<String, Instant> locks = attempts.locks();
        return accounts.list(caller.tenant()).stream().map(a -> view(a, caller, locks)).toList();
    }

    @Audited("account.create")
    public IssuedPassword create(String username, AccountDraft draft, Scope caller) {
        require(caller);
        String name = username.trim().toLowerCase(Locale.ROOT);
        if (!USERNAME.matcher(name).matches()) {
            throw invalid("账号需为 2 到 64 位小写字母、数字或 . _ - @，并以字母或数字开头");
        }
        Scope scope = scope(new Scope(caller.tenant(), "w1", name, Set.of(), Map.of(), 0), draft);
        String password = PasswordRules.temporary();
        LocalAccount account =
                new LocalAccount(scope, hash(password), name(draft), email(draft), true, true);
        transaction.executeWithoutResult(status -> {
            if (accounts.findByUsername(caller.tenant(), name).isPresent()) {
                throw new BiException(ErrorCode.CONFLICT, "账号「" + name + "」已存在");
            }
            if (directory.find(caller.tenant(), name).isPresent()) {
                // The rest of the platform tells users apart by id only, so this would hand over
                // the data.
                throw new BiException(ErrorCode.CONFLICT, "「" + name + "」已被单点登录用户使用，请换一个账号");
            }
            if (!accounts.saveIfAbsent(account, clock.instant())) {
                throw new BiException(ErrorCode.CONFLICT, "账号「" + name + "」已存在");
            }
            directory.record(
                    new UserProfile(
                            scope, account.displayName(), account.email(), clock.instant()));
        });
        guard.unlock(caller.tenant(), name);
        return new IssuedPassword(view(account, caller, Map.of()), password);
    }

    @Audited("account.update")
    public AccountView update(String username, AccountDraft draft, Scope caller) {
        require(caller);
        LocalAccount saved =
                change(
                        username,
                        caller,
                        a -> {
                            Scope scope = scope(a.scope(), draft);
                            if (a.username().equals(caller.userId())
                                    && a.scope().isAdmin()
                                    && !scope.isAdmin()) {
                                throw new BiException(ErrorCode.CONFLICT, "不能移除自己的平台管理员角色");
                            }
                            return a.withProfile(scope, name(draft), email(draft));
                        });
        // Work done while the user is away follows the new roles at once.
        directory
                .find(caller.tenant(), saved.username())
                .ifPresent(p ->
                        directory.record(
                                new UserProfile(
                                        saved.scope(),
                                        saved.displayName(),
                                        saved.email(),
                                        p.seenAt())));
        return view(saved, caller, attempts.locks());
    }

    @Audited("account.enable")
    public AccountView enable(String username, boolean enabled, Scope caller) {
        require(caller);
        if (!enabled && username.equals(caller.userId())) {
            throw new BiException(ErrorCode.CONFLICT, "不能停用自己的账号");
        }
        LocalAccount saved =
                change(username, caller, a -> a.enabled() == enabled ? a : a.withEnabled(enabled));
        return view(saved, caller, attempts.locks());
    }

    @Audited("account.password.reset")
    public IssuedPassword resetPassword(String username, Scope caller) {
        require(caller);
        if (username.equals(caller.userId())) {
            throw new BiException(ErrorCode.CONFLICT, "请在右上角用「修改密码」更换自己的密码");
        }
        String password = PasswordRules.temporary();
        String hash = hash(password);
        LocalAccount saved = change(username, caller, a -> a.withPassword(hash, true));
        guard.unlock(caller.tenant(), saved.username());
        return new IssuedPassword(view(saved, caller, Map.of()), password);
    }

    @Audited("account.unlock")
    public AccountView unlock(String username, Scope caller) {
        require(caller);
        LocalAccount account =
                accounts.findByUsername(caller.tenant(), username)
                        .orElseThrow(() -> missing(username));
        guard.unlock(caller.tenant(), username);
        return view(account, caller, Map.of());
    }

    private LocalAccount change(String username, Scope caller, UnaryOperator<LocalAccount> edit) {
        LocalAccount saved =
                transaction.execute(status -> {
                    // All rows are held, so two administrators cannot remove each other at the same
                    // time.
                    List<LocalAccount> all = accounts.lock(caller.tenant());
                    LocalAccount before =
                            all.stream()
                                    .filter(a -> a.username().equals(username))
                                    .findFirst()
                                    .orElseThrow(() -> missing(username));
                    LocalAccount after = edit.apply(before);
                    boolean adminLeft =
                            administers(after)
                                    || all.stream()
                                            .anyMatch(a ->
                                                    !a.username().equals(username)
                                                            && administers(a));
                    if (administers(before) && !adminLeft) {
                        throw new BiException(ErrorCode.CONFLICT, "至少要保留一个可用的平台管理员账号");
                    }
                    accounts.update(after, clock.instant());
                    return after;
                });
        return Objects.requireNonNull(saved);
    }

    private static boolean administers(LocalAccount a) {
        return a.enabled() && a.scope().isAdmin();
    }

    private static AccountView view(LocalAccount a, Scope caller, Map<String, Instant> locks) {
        return new AccountView(
                a.username(),
                a.displayName(),
                a.email(),
                a.scope().roles(),
                a.scope().clearance(),
                a.enabled(),
                a.mustChangePassword(),
                a.lastLoginAt(),
                locks.get(LoginGuard.accountBucket(a.scope().tenant(), a.username())),
                a.username().equals(caller.userId()));
    }

    /** The identity with the draft's roles and clearance; tenant and row attributes stay. */
    private Scope scope(Scope base, AccountDraft draft) {
        List<String> roles = draft.roles();
        if (roles == null || roles.isEmpty()) {
            throw invalid("请至少选择一个角色");
        }
        // A role the account already has may stay, even when no domain mentions it any more.
        if (!roles.stream().allMatch(r -> base.hasRole(r) || roles().contains(r))) {
            throw invalid("角色不正确");
        }
        Integer clearance = draft.clearance();
        if (clearance == null || clearance < 0 || clearance > 3) {
            throw invalid("密级需在 0 到 3 之间");
        }
        return new Scope(
                base.tenant(),
                base.workspace(),
                base.userId(),
                new LinkedHashSet<>(roles),
                base.attributes(),
                clearance);
    }

    private static String name(AccountDraft draft) {
        String name = Objects.requireNonNullElse(draft.displayName(), "").trim();
        if (name.isEmpty() || name.length() > MAX_NAME) {
            throw invalid("姓名需为 1 到 " + MAX_NAME + " 个字");
        }
        return name;
    }

    private static @Nullable String email(AccountDraft draft) {
        String email = Objects.requireNonNullElse(draft.email(), "").trim();
        if (email.isEmpty()) {
            return null;
        }
        if (email.length() > MAX_EMAIL || !EMAIL.matcher(email).matches()) {
            throw invalid("邮箱格式不正确");
        }
        return email;
    }

    private String hash(String password) {
        return Objects.requireNonNull(passwords.encode(password));
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    private static BiException missing(String username) {
        return new BiException(ErrorCode.NOT_FOUND, "账号「" + username + "」不存在");
    }
}

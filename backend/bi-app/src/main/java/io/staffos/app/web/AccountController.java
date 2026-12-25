package io.staffos.app.web;

import io.staffos.app.store.AccountAdmin;
import io.staffos.app.store.AccountAdmin.AccountDraft;
import io.staffos.app.store.AccountAdmin.AccountView;
import io.staffos.app.store.AccountAdmin.IssuedPassword;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Built-in accounts of a standalone deployment, for its administrators. */
@RestController
@RequestMapping("/api/v1/accounts")
public class AccountController {
    private final AccountAdmin accounts;

    public AccountController(AccountAdmin accounts) {
        this.accounts = accounts;
    }

    /**
     * What the caller can do here.
     *
     * @param canManage whether the caller can manage built-in accounts
     * @param roles roles that can be given to an account
     */
    public record AccountCapabilities(boolean canManage, List<String> roles) {}

    /** A new account. */
    public record NewAccount(
            @NotBlank String username,
            @Nullable String displayName,
            @Nullable String email,
            @Nullable List<String> roles,
            @Nullable Integer clearance) {}

    /** Whether the account may sign in. */
    public record AccountState(boolean enabled) {}

    @GetMapping("/capabilities")
    public AccountCapabilities capabilities() {
        boolean manage = accounts.canManage(CurrentScope.get());
        return new AccountCapabilities(manage, manage ? accounts.roles() : List.of());
    }

    @GetMapping
    public List<AccountView> list() {
        return accounts.list(CurrentScope.get());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public IssuedPassword create(@Valid @RequestBody NewAccount in) {
        AccountDraft draft =
                new AccountDraft(in.displayName(), in.email(), in.roles(), in.clearance());
        return accounts.create(in.username(), draft, CurrentScope.get());
    }

    @PutMapping("/{username}")
    public AccountView update(@PathVariable String username, @RequestBody AccountDraft draft) {
        return accounts.update(username, draft, CurrentScope.get());
    }

    @PutMapping("/{username}/state")
    public AccountView state(@PathVariable String username, @RequestBody AccountState state) {
        return accounts.enable(username, state.enabled(), CurrentScope.get());
    }

    @PostMapping("/{username}/password")
    public IssuedPassword resetPassword(@PathVariable String username) {
        return accounts.resetPassword(username, CurrentScope.get());
    }

    @DeleteMapping("/{username}/lock")
    public AccountView unlock(@PathVariable String username) {
        return accounts.unlock(username, CurrentScope.get());
    }
}

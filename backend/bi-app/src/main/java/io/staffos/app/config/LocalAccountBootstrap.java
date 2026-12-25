package io.staffos.app.config;

import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.governance.security.DevTokenController;
import io.staffos.governance.security.LocalAccount;
import io.staffos.governance.security.LocalAccountStore;
import io.staffos.governance.security.PasswordRules;
import io.staffos.governance.security.SecurityProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Seeds initial local accounts on startup without overwriting existing rows or user-changed
 * passwords. Always ensures an {@code admin} account exists when local login is enabled, and also
 * seeds the built-in persona accounts when demo mode or dev/e2e profiles are active.
 */
@Component
public class LocalAccountBootstrap implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(LocalAccountBootstrap.class);
    private static final String DEFAULT_TENANT = LocalAccountStore.TENANT;
    private static final String DEFAULT_DEMO_PASSWORD = "Admin@123456";

    private final LocalAccountStore accounts;
    private final UserDirectory directory;
    private final PasswordEncoder passwords;
    private final SecurityProperties security;
    private final PlatformProperties platform;
    private final Environment environment;
    private final Clock clock;

    public LocalAccountBootstrap(
            LocalAccountStore accounts,
            UserDirectory directory,
            PasswordEncoder passwords,
            SecurityProperties security,
            PlatformProperties platform,
            Environment environment,
            Clock clock) {
        this.accounts = accounts;
        this.directory = directory;
        this.passwords = passwords;
        this.security = security;
        this.platform = platform;
        this.environment = environment;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!security.localAuthEnabled()) {
            return;
        }
        PlatformProperties.Demo demo = platform.demo();
        boolean devOrE2e = environment.acceptsProfiles(Profiles.of("dev", "e2e"));
        boolean demoMode = (demo != null && demo.enabled()) || devOrE2e;
        SecurityProperties.Local local = security.local();
        String configured = local == null ? null : local.bootstrapPassword();
        boolean hasConfigured = configured != null && !configured.isBlank();

        String rawPassword;
        boolean generated = false;
        if (hasConfigured) {
            rawPassword = configured.trim();
        } else if (devOrE2e) {
            rawPassword = DEFAULT_DEMO_PASSWORD;
        } else if (accounts.count(DEFAULT_TENANT) == 0) {
            rawPassword = PasswordRules.temporary();
            generated = true;
        } else {
            return;
        }

        Instant now = clock.instant();
        String hash = passwords.encode(rawPassword);
        if (hash == null || hash.isBlank()) {
            throw new IllegalStateException("Failed to encode bootstrap password");
        }

        Scope adminScope =
                new Scope(
                        DEFAULT_TENANT,
                        "w1",
                        "admin",
                        new LinkedHashSet<>(
                                Set.of(
                                        "admin",
                                        "analyst",
                                        "data_steward",
                                        "supply_analyst",
                                        "sql_explorer")),
                        Map.of(),
                        3);
        boolean adminCreated =
                seed(
                        new LocalAccount(
                                adminScope, hash, "系统管理员", "admin@example.com", true, generated),
                        now);

        if (demoMode) {
            for (UserProfile p : DevTokenController.profiles(now)) {
                seed(new LocalAccount(p.scope(), hash, p.name(), p.email(), true, false), now);
            }
        }

        if (adminCreated && generated) {
            LOG.warn(
                    "Initialized default local admin account 'admin' with generated temporary"
                            + " password: {} (it must be changed at the first sign-in)",
                    rawPassword);
        } else if (adminCreated) {
            LOG.info(
                    "Initialized local accounts for tenant '{}' (demoPersonas={})",
                    DEFAULT_TENANT,
                    demoMode);
        }
    }

    private boolean seed(LocalAccount account, Instant now) {
        boolean created = accounts.saveIfAbsent(account, now);
        if (created
                || directory.find(account.scope().tenant(), account.scope().userId()).isEmpty()) {
            directory.record(
                    new UserProfile(account.scope(), account.displayName(), account.email(), now));
        }
        return created;
    }
}

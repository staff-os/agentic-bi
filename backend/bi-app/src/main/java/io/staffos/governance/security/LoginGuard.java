package io.staffos.governance.security;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Stops password guessing: a few failures lock the account, more failures from one address lock the
 * address. Unknown usernames are counted the same way, so a lock says nothing about whether an
 * account exists.
 */
@Component
public class LoginGuard {
    private static final Logger LOG = LoggerFactory.getLogger(LoginGuard.class);
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]+");
    private static final String FORWARDED = "X-Forwarded-For";

    private final SecurityProperties props;
    private final ObjectProvider<AttemptStore> store;
    private final AtomicBoolean warned = new AtomicBoolean();

    public LoginGuard(SecurityProperties props, ObjectProvider<AttemptStore> store) {
        this.props = props;
        this.store = store;
    }

    /** A counted attempt; it stands as a failure unless {@link LoginGuard#succeeded} is called. */
    public record Attempt(@Nullable String account, @Nullable String source) {}

    /** Counts a password sign-in, or refuses it when the account or its address is locked. */
    public Attempt signIn(String tenant, String username, HttpServletRequest request) {
        return begin(accountBucket(tenant, username), sourceBucket(request));
    }

    /** Counts a single sign-on callback by its address only. */
    public Attempt callback(HttpServletRequest request) {
        return begin(null, sourceBucket(request));
    }

    /** Counts a check of the current password by someone who is signed in. */
    public Attempt confirm(String tenant, String username) {
        return begin(Hashing.sha256("password|" + tenant + "|" + username), null);
    }

    private Attempt begin(@Nullable String account, @Nullable String source) {
        AttemptStore attempts = store.getIfAvailable();
        if (attempts == null) {
            return new Attempt(null, null);
        }
        SecurityProperties.Login login = props.loginLimits();
        if (source != null) {
            attempts.take(source, login.sourceFailures(), login.window())
                    .ifPresent(wait -> {
                        throw locked("当前网络登录失败次数过多", wait);
                    });
        }
        if (account != null) {
            attempts.take(account, login.maxFailures(), login.window())
                    .ifPresent(wait -> {
                        if (source != null) {
                            // No password was checked, so this does not count against the address.
                            attempts.giveBack(source);
                        }
                        throw locked("密码错误次数过多", wait);
                    });
        }
        return new Attempt(account, source);
    }

    /** The password was right: forget the account's failures and this address's attempt. */
    public void succeeded(Attempt attempt) {
        AttemptStore attempts = store.getIfAvailable();
        if (attempts == null) {
            return;
        }
        if (attempt.account() != null) {
            attempts.clear(attempt.account());
        }
        if (attempt.source() != null) {
            attempts.giveBack(attempt.source());
        }
    }

    /** Lifts an account's locks. */
    public void unlock(String tenant, String username) {
        AttemptStore attempts = store.getIfAvailable();
        if (attempts != null) {
            attempts.clear(accountBucket(tenant, username));
            attempts.clear(Hashing.sha256("password|" + tenant + "|" + username));
        }
    }

    public static String accountBucket(String tenant, String username) {
        return Hashing.sha256("account|" + tenant + "|" + username);
    }

    private static BiException locked(String why, Duration wait) {
        long seconds = Math.max(1, wait.plusMillis(999).toSeconds());
        return new BiException(
                ErrorCode.RATE_LIMITED,
                why + "，请 " + (seconds + 59) / 60 + " 分钟后再试",
                Map.of("retryAfterSeconds", seconds));
    }

    private @Nullable String sourceBucket(HttpServletRequest request) {
        String address = address(request, props.trustedProxies());
        if (address == null) {
            if (warned.compareAndSet(false, true)) {
                LOG.warn(
                        "Sign-in attempts are not limited by address: requests come through a proxy"
                                + " but BI_AUTH_TRUSTED_PROXIES is not set");
            }
            return null;
        }
        return Hashing.sha256("source|" + address);
    }

    /**
     * The caller's address, as far as it can be trusted.
     *
     * @param trusted number of own proxies in front of the platform; null when not configured
     * @return the address, or null when the request was forwarded by proxies nobody vouched for
     */
    static @Nullable String address(HttpServletRequest request, @Nullable Integer trusted) {
        List<String> chain = new ArrayList<>();
        for (String header : Collections.list(request.getHeaders(FORWARDED))) {
            Arrays.stream(header.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .forEach(chain::add);
        }
        if (trusted == null && !chain.isEmpty()) {
            return null;
        }
        if (trusted == null || trusted == 0 || chain.isEmpty()) {
            return network(request.getRemoteAddr());
        }
        // Each trusted proxy appended the address it saw; whatever is further left can be made up.
        return network(chain.get(Math.max(0, chain.size() - trusted)));
    }

    /** IPv6 callers usually own a whole /64, so it counts as one address. */
    private static String network(String address) {
        if (address.indexOf(':') < 0 || !IPV6.matcher(address).matches()) {
            return address;
        }
        try {
            InetAddress parsed = InetAddress.getByName(address);
            if (parsed instanceof Inet6Address v6) {
                byte[] prefix = Arrays.copyOf(Arrays.copyOf(v6.getAddress(), 8), 16);
                return InetAddress.getByAddress(prefix).getHostAddress() + "/64";
            }
            return parsed.getHostAddress();
        } catch (UnknownHostException e) {
            return address;
        }
    }
}

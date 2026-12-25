package io.staffos.governance.security;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

/**
 * Checks on every request that a session the platform issued still counts, so disabling an account
 * or resetting its password takes effect at once instead of when the token expires.
 */
final class SessionCheck {
    private final SecurityProperties props;
    private final ObjectProvider<LocalAccountStore> accounts;

    SessionCheck(SecurityProperties props, ObjectProvider<LocalAccountStore> accounts) {
        this.props = props;
        this.accounts = accounts;
    }

    /** The account behind a local session, as it is now. */
    LocalAccount account(Jwt jwt) {
        LocalAccountStore store = accounts.getIfAvailable();
        if (!props.localAuthEnabled() || store == null) {
            throw ended();
        }
        return store.findByUsername(
                        String.valueOf(jwt.getClaimAsString("tenant")), jwt.getSubject())
                .filter(LocalAccount::enabled)
                .filter(a -> a.sessionVersion() == SessionTokens.version(jwt))
                .orElseThrow(SessionCheck::ended);
    }

    void requireSso() {
        if (props.ssoClient() == null) {
            throw ended();
        }
    }

    private static InvalidBearerTokenException ended() {
        return new InvalidBearerTokenException("The session has ended");
    }
}

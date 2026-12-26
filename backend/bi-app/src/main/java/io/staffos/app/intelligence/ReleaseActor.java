package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.OntologyPaths.hidden;

import io.staffos.common.Scope;
import io.staffos.common.ScopeResolver;
import io.staffos.common.directory.UserDirectory;
import io.staffos.governance.security.LocalAccountStore;
import org.springframework.stereotype.Component;

/** 后台核验和发布时重新应用账号状态与平台授权。 */
@Component
record ReleaseActor(UserDirectory directory, LocalAccountStore accounts, ScopeResolver grants) {
    Scope current(String tenant, String user) {
        var s =
                accounts.findByUsername(tenant, user)
                        .map(a -> {
                            if (!a.enabled()) {
                                throw hidden();
                            }
                            return a.scope();
                        })
                        .orElseGet(() ->
                                directory
                                        .find(tenant, user)
                                        .orElseThrow(OntologyPaths::hidden)
                                        .scope());
        return grants.resolve(s);
    }
}

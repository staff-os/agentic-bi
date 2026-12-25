package io.staffos.governance;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.governance.security.CurrentScope;
import io.staffos.governance.security.JwtScopeConverter;
import io.staffos.governance.security.ScopeAuthentication;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

class ScopeResolutionTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static Jwt jwt() {
        return Jwt.withTokenValue("t")
                .header("alg", "none")
                .subject("alice")
                .claim("tenant", "t1")
                .claim("roles", List.of("analyst"))
                .claim("attrs", Map.of("area", List.of("华东")))
                .claim("clearance", 1)
                .build();
    }

    @Test
    void grantsAreAddedAndTheIdentityIsKept() {
        JwtScopeConverter converter =
                new JwtScopeConverter(id ->
                        new Scope(
                                id.tenant(),
                                id.workspace(),
                                id.userId(),
                                id.roles(),
                                Map.of("area", List.of("华东", "华南")),
                                2,
                                Set.of("g1")));
        ScopeAuthentication a = (ScopeAuthentication) converter.convert(jwt());
        SecurityContextHolder.getContext().setAuthentication(a);
        assertThat(CurrentScope.get().groups()).containsExactly("g1");
        assertThat(CurrentScope.get().clearance()).isEqualTo(2);
        assertThat(CurrentScope.identity().groups()).isEmpty();
        assertThat(CurrentScope.identity().attribute("area")).containsExactly("华东");
    }

    @Test
    void withoutAResolverTheIdentityIsTheScope() {
        ScopeAuthentication a = (ScopeAuthentication) new JwtScopeConverter().convert(jwt());
        assertThat(a.identity()).isEqualTo(a.scope());
    }
}

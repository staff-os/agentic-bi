package io.staffos.governance.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class LoginAddressTest {

    private static MockHttpServletRequest from(String remote, String... forwarded) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(remote);
        for (String f : forwarded) {
            r.addHeader("X-Forwarded-For", f);
        }
        return r;
    }

    @Test
    void onlyAddressesAddedByOwnProxiesCount() {
        assertThat(LoginGuard.address(from("10.0.0.9", "1.1.1.1, 203.0.113.7"), 1))
                .isEqualTo("203.0.113.7");
        assertThat(LoginGuard.address(from("10.0.0.9", "1.1.1.1", "203.0.113.7, 10.0.0.8"), 2))
                .isEqualTo("203.0.113.7");
        assertThat(LoginGuard.address(from("203.0.113.7", "1.1.1.1"), 0)).isEqualTo("203.0.113.7");
        assertThat(LoginGuard.address(from("203.0.113.7"), 1)).isEqualTo("203.0.113.7");
    }

    @Test
    void withoutConfigurationForwardedRequestsHaveNoKnownAddress() {
        assertThat(LoginGuard.address(from("203.0.113.7"), null)).isEqualTo("203.0.113.7");
        assertThat(LoginGuard.address(from("10.0.0.9", "203.0.113.7"), null)).isNull();
    }

    @Test
    void anIpv6NetworkCountsAsOneAddress() {
        String one = LoginGuard.address(from("2001:db8:1:2::1"), 0);
        assertThat(LoginGuard.address(from("2001:db8:1:2:ffff::9"), 0)).isEqualTo(one);
        assertThat(LoginGuard.address(from("2001:db8:1:3::1"), 0)).isNotEqualTo(one);
        assertThat(LoginGuard.address(from("::ffff:203.0.113.7"), 0)).isEqualTo("203.0.113.7");
        assertThat(LoginGuard.address(from("x", "not an address:1"), 1))
                .isEqualTo("not an address:1");
    }
}

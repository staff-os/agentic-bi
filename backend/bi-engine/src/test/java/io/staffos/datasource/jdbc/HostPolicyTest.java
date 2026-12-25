package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.UnknownHostException;
import java.util.List;
import org.junit.jupiter.api.Test;

class HostPolicyTest {

    @Test
    void blocksListedHostsAndLinkLocalAddresses() throws Exception {
        var policy = new HostPolicy(List.of(" Metadata.Internal ", "10.9.9.9", ""), true);
        assertThat(policy.allows("metadata.internal")).isFalse();
        assertThat(policy.allows("10.9.9.9")).isFalse();
        assertThat(policy.allows("169.254.169.254")).isFalse();
        assertThat(policy.allows("127.0.0.1")).isTrue();
        assertThat(policy.allows("10.0.0.1")).isTrue();
    }

    @Test
    void linkLocalCanBeAllowed() throws Exception {
        assertThat(new HostPolicy(null, false).allows("169.254.1.1")).isTrue();
    }

    @Test
    void unknownNamesFail() {
        assertThatThrownBy(() -> new HostPolicy(List.of(), true).allows("no-such-host.invalid"))
                .isInstanceOf(UnknownHostException.class);
    }

    @Test
    void blocksLoopbackAndAnyLocalWhenEnabled() throws Exception {
        var strict = new HostPolicy(List.of(), true, true);
        assertThat(strict.allows("127.0.0.1")).isFalse();
        assertThat(strict.allows("localhost")).isFalse();
        assertThat(strict.allows("0.0.0.0")).isFalse();
        assertThat(strict.allows("10.0.0.1")).isTrue();
    }
}

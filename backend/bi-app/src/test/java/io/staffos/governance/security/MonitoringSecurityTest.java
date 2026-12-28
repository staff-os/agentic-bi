package io.staffos.governance.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.governance.security.MonitoringSecurity.Collector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

class MonitoringSecurityTest {
    private static final String TOKEN = "test-only-internal-collector-value";

    private static MockHttpServletRequest request(String token) {
        var request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    @Test
    void absentWeakAndUnreadableCredentialsFailClosed(@TempDir Path dir) {
        assertThat(Collector.from("", "", "").allows(request(""))).isFalse();
        assertThat(Collector.from("short", "", "").allows(request("short"))).isFalse();
        String file = dir.resolve("not-found").toString();
        assertThat(Collector.from("", file, "").allows(request(TOKEN))).isFalse();
        assertThat(Collector.from(TOKEN, file, "").allows(request(TOKEN))).isFalse();
        assertThat(Collector.from(TOKEN, "", "bad-host").allows(request(TOKEN))).isFalse();
    }

    @Test
    void mountedSecretIsOnlyValidFromTheConfiguredPeer(@TempDir Path dir) throws IOException {
        var file = Files.writeString(dir.resolve("metrics"), TOKEN + "\n");
        var collector = Collector.from("", file.toString(), "192.0.2.39");
        var request = request(TOKEN);
        assertThat(collector.allows(request)).isFalse();
        request.setRemoteAddr("192.0.2.39");
        assertThat(collector.allows(request)).isTrue();
    }
}

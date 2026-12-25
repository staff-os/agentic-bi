package io.staffos.common.directory;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class UserProfileTest {
    private static final Instant SEEN = Instant.parse("2026-12-01T00:00:00Z");
    private static final UserProfile ALICE =
            new UserProfile(
                    new Scope(
                            "t1",
                            "w1",
                            "alice",
                            Set.of("analyst"),
                            Map.of("area", List.of("华东")),
                            1),
                    "华东分析师",
                    "alice@example.com",
                    SEEN);

    @Test
    void exposesTheScopeIdentity() {
        assertThat(ALICE.tenant()).isEqualTo("t1");
        assertThat(ALICE.userId()).isEqualTo("alice");
    }

    @Test
    void permissionsGoStaleAfterThirtyDays() {
        assertThat(ALICE.stale(SEEN.plus(Duration.ofDays(30)))).isFalse();
        assertThat(ALICE.stale(SEEN.plus(Duration.ofDays(30)).plusSeconds(1))).isTrue();
    }
}

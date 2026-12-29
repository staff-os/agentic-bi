package io.staffos.governance.limits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RateLimitInterceptorTest {
    private final AtomicLong clock = new AtomicLong();
    private final RateLimitInterceptor limits =
            new RateLimitInterceptor(
                    new ResourceLimits(
                            10,
                            100,
                            5,
                            Duration.ofSeconds(1),
                            Duration.ofSeconds(5),
                            2,
                            Map.of(RequestGroup.QUESTION, 1),
                            1),
                    clock::get);

    @Test
    void retryUsesRemainingWindowAndDoesNotReserveTheNextOne() {
        limits.acquire("a/b", "c", RequestGroup.QUESTION);
        limits.acquire("a", "b/c", RequestGroup.QUESTION);
        limits.acquire("other", "c", RequestGroup.QUESTION);
        limits.acquire("a/b", "other", RequestGroup.QUESTION);
        limits.releaseUnused();
        clock.set(Duration.ofMillis(58100).toNanos());
        for (long seconds : new long[] {2, 1}) {
            var ex =
                    catchThrowableOfType(
                            BiException.class,
                            () -> limits.acquire("a/b", "c", RequestGroup.QUESTION));
            assertThat(ex.code()).isEqualTo(ErrorCode.RATE_LIMITED);
            assertThat(ex.details())
                    .containsEntry("retryAfterSeconds", seconds)
                    .containsEntry("requestGroup", "QUESTION");
            clock.addAndGet(Duration.ofSeconds(1).toNanos());
        }
        limits.acquire("a/b", "c", RequestGroup.QUESTION);
        clock.addAndGet(Duration.ofMinutes(2).toNanos());
        limits.releaseUnused();
        limits.acquire("a/b", "c", RequestGroup.QUESTION);
    }

    @Test
    void simultaneousRequestsShareTheBudgetAndDoNotStarveOtherGroups() {
        var accepted = new AtomicInteger();
        var rejected = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 64; i++) {
                pool.execute(() -> {
                    try {
                        limits.acquire("tenant", "user", RequestGroup.HISTORY);
                        accepted.incrementAndGet();
                    } catch (BiException ex) {
                        if (ex.code() == ErrorCode.RATE_LIMITED) {
                            rejected.incrementAndGet();
                        }
                    }
                });
            }
        }
        assertThat(accepted.get()).isEqualTo(2);
        assertThat(rejected.get()).isEqualTo(62);
        for (RequestGroup group : RequestGroup.values()) {
            if (group != RequestGroup.HISTORY) {
                limits.acquire("tenant", "user", group);
            }
        }
    }

    @Test
    void readAndWriteDoNotShareAWhitelistByAccident() {
        assertThat(RequestGroup.of("HEAD", "/api/v1/sessions/{id}/history"))
                .isEqualTo(RequestGroup.HISTORY);
        assertThat(RequestGroup.of("POST", "/api/v1/question-files"))
                .isEqualTo(RequestGroup.GENERAL);
        assertThat(RequestGroup.of("GET", "/api/v1/question-files/{key}"))
                .isEqualTo(RequestGroup.WORKSPACE);
        assertThat(RequestGroup.of("GET", "/api/v1/sessions/{id}/reports/{seq}/markdown"))
                .isEqualTo(RequestGroup.GENERAL);
        assertThat(RequestGroup.of("POST", "/api/v1/diagnostics/operations/{id}/receipt"))
                .isEqualTo(RequestGroup.RECEIPT);
    }
}

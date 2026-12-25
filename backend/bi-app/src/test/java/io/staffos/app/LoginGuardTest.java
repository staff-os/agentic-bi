package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.staffos.app.store.JdbcAttemptStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

class LoginGuardTest extends ApiTestSupport {
    private static final Duration WINDOW = Duration.ofMinutes(15);

    @Autowired JdbcClient jdbc;
    @Autowired PlatformTransactionManager manager;

    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM login_attempt").update();
    }

    private int login(String user, String password, String address) throws Exception {
        return mvc.perform(
                        post("/api/v1/auth/login")
                                .with(r -> {
                                    r.setRemoteAddr(address);
                                    return r;
                                })
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"username\":\""
                                                + user
                                                + "\",\"password\":\""
                                                + password
                                                + "\"}"))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    @Test
    void unknownAccountsLockLikeRealOnes() throws Exception {
        for (String user : List.of("bob", "nobody-here")) {
            for (int i = 0; i < 5; i++) {
                assertThat(login(user, "wrong-password", "10.0.0.1")).isEqualTo(401);
            }
            assertThat(login(user, "Admin@123456", "10.0.0.2")).isEqualTo(429);
        }
        assertThat(login("sam", "Admin@123456", "10.0.0.1")).isEqualTo(200);
        assertThat(jdbc.sql("SELECT bucket FROM login_attempt").query(String.class).list())
                .isNotEmpty()
                .allMatch(b -> b.matches("[0-9a-f]{64}"));
    }

    @Test
    void aSuccessfulSignInForgetsEarlierMistakes() throws Exception {
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 4; i++) {
                assertThat(login("bob", "wrong-password", "10.0.1.1")).isEqualTo(401);
            }
            assertThat(login("bob", "Admin@123456", "10.0.1.1")).isEqualTo(200);
        }
    }

    @Test
    void oneAddressCannotTryManyAccounts() throws Exception {
        for (int i = 0; i < 30; i++) {
            assertThat(login("spray-" + i, "Admin@123456", "10.0.2.1")).isEqualTo(401);
        }
        assertThat(login("bob", "Admin@123456", "10.0.2.1")).isEqualTo(429);
        assertThat(login("bob", "Admin@123456", "10.0.2.2")).isEqualTo(200);
    }

    @Test
    void simultaneousGuessesCannotPassTheLimitTogether() throws Exception {
        List<Callable<Integer>> guesses = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            guesses.add(() -> login("bob", "wrong-password", "10.0.3.1"));
        }
        List<Integer> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (Future<Integer> f : pool.invokeAll(guesses)) {
                results.add(f.get());
            }
        }
        assertThat(results).filteredOn(s -> s == 401).hasSize(5);
        assertThat(results).filteredOn(s -> s == 429).hasSize(15);
    }

    @Test
    void theCurrentPasswordCannotBeGuessedFromAnOpenSession() throws Exception {
        String token =
                com.jayway.jsonpath.JsonPath.read(
                        body(
                                post("/api/v1/auth/login")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                q("{'username':'bob','password':'Admin@123456'}"))),
                        "$.token");
        String guess = q("{'currentPassword':'wrong','newPassword':'Another-2026'}");
        for (int i = 0; i < 5; i++) {
            assertThat(
                            mvc.perform(json(post("/api/v1/auth/password"), token, guess))
                                    .andReturn()
                                    .getResponse()
                                    .getStatus())
                    .isEqualTo(400);
        }
        assertThat(
                        mvc.perform(json(post("/api/v1/auth/password"), token, guess))
                                .andReturn()
                                .getResponse()
                                .getStatus())
                .isEqualTo(429);
        // The session itself goes on.
        assertThat(
                        mvc.perform(as(get("/api/v1/auth/me"), token))
                                .andReturn()
                                .getResponse()
                                .getStatus())
                .isEqualTo(200);
    }

    /** A clock the test moves. */
    private static final class Moving extends Clock {
        private Instant now = Instant.parse("2026-12-15T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void locksAndCountsExpire() {
        Moving clock = new Moving();
        JdbcAttemptStore store = new JdbcAttemptStore(jdbc, manager, clock);
        assertThat(store.take("a", 2, WINDOW)).isEmpty();
        clock.now = clock.now.plus(Duration.ofMinutes(14));
        assertThat(store.take("a", 2, WINDOW)).isEmpty();
        assertThat(store.locks()).containsKey("a");
        clock.now = clock.now.plus(Duration.ofMinutes(5));
        assertThat(store.take("a", 2, WINDOW)).contains(Duration.ofMinutes(10));
        store.purge(WINDOW);
        assertThat(store.take("a", 2, WINDOW)).as("a purge keeps running locks").isPresent();

        // After the lock the account gets its full number of tries again.
        clock.now = clock.now.plus(Duration.ofMinutes(10));
        assertThat(store.locks()).isEmpty();
        assertThat(store.take("a", 2, WINDOW)).isEmpty();
        assertThat(store.locks()).isEmpty();

        // A mistake from long ago does not add up with a new one.
        clock.now = clock.now.plus(WINDOW);
        assertThat(store.take("a", 2, WINDOW)).isEmpty();
        assertThat(store.locks()).isEmpty();
        clock.now = clock.now.plus(WINDOW).plusSeconds(1);
        store.purge(WINDOW);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM login_attempt").query(Long.class).single())
                .isZero();
    }
}

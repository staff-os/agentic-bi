package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.ArrayDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QuestionGateTest {
    private final QuestionGate gate = new QuestionGate();
    private final AtomicInteger runs = new AtomicInteger();

    @Test
    void reservationSpansQueueAndExecutionButNotOtherSessions() {
        var queue = new ArrayDeque<Runnable>();
        try (var first =
                gate.reserve(
                        "shared",
                        () -> {
                            assertBusy();
                            runs.incrementAndGet();
                        })) {
            assertBusy();
            first.submit(queue::add);
            assertThatThrownBy(() -> first.submit(queue::add))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertBusy();
        gate.run("other", runs::incrementAndGet);
        assertThat(runs).hasValue(1);
        queue.remove().run();
        gate.run("shared", runs::incrementAndGet);
        assertThat(runs).hasValue(3);
    }

    private void assertBusy() {
        assertThatThrownBy(() -> gate.run("shared", runs::incrementAndGet))
                .isInstanceOfSatisfying(
                        BiException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.CONFLICT));
    }

    @Test
    void failureBeforeDispatchRejectionAndWorkerFailureAllReleaseTheirOwnReservation() {
        var dropped = gate.reserve("shared", runs::incrementAndGet);
        dropped.close();
        assertThatThrownBy(() -> dropped.submit(Runnable::run))
                .isInstanceOf(IllegalStateException.class);
        try (var rejected = gate.reserve("shared", runs::incrementAndGet)) {
            assertThatThrownBy(() ->
                            rejected.submit(t -> {
                                throw new RejectedExecutionException();
                            }))
                    .isInstanceOf(RejectedExecutionException.class);
        }
        var queue = new ArrayDeque<Runnable>();
        try (var failed =
                gate.reserve(
                        "shared",
                        () -> {
                            throw new IllegalStateException();
                        })) {
            failed.submit(queue::add);
        }
        assertThatThrownBy(queue.remove()::run).isInstanceOf(IllegalStateException.class);
        gate.run("shared", runs::incrementAndGet);
        assertThat(runs).hasValue(1);
    }
}

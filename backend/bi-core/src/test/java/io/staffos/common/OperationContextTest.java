package io.staffos.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.OperationContext.Outcome;
import io.staffos.common.OperationContext.Stage;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class OperationContextTest {
    private record Recorder(String id, List<String> events) implements OperationContext.Listener {
        public void started(Stage stage) {
            events.add(stage.name());
        }

        public void finished(Stage stage, long nanos, String result) {
            assertThat(nanos).isNotNegative();
            events.add(result);
        }

        public void outcome(Outcome outcome) {
            events.add(outcome.name());
        }
    }

    @Test
    void nestedBindingsAndWorkerFailuresRestoreTheOriginalContext() throws Exception {
        var first = new Recorder("first", new ArrayList<>());
        var second = new Recorder("second", new ArrayList<>());
        Runnable noContext =
                OperationContext.wrap(() -> assertThat(OperationContext.current()).isNull());
        try (var worker = Executors.newSingleThreadExecutor();
                var bound = OperationContext.bind(first)) {
            noContext.run();
            assertThat(OperationContext.current()).isSameAs(first);
            var job =
                    OperationContext.wrap(() -> {
                        OperationContext.outcome(Outcome.DATA);
                        throw new IllegalStateException();
                    });
            try (var nested = OperationContext.bind(second)) {
                assertThatThrownBy(job::run).isInstanceOf(IllegalStateException.class);
                assertThat(OperationContext.current()).isSameAs(second);
                var result = worker.submit(OperationContext.callable(OperationContext::current));
                assertThat(result.get()).isSameAs(second);
                assertThat(worker.submit(OperationContext::current).get()).isNull();
            }
            assertThat(OperationContext.current()).isSameAs(first);
            var failure = new IllegalStateException(new HttpTimeoutException("敏感内容"));
            assertThatThrownBy(() ->
                            OperationContext.measure(
                                    Stage.MODEL,
                                    () -> {
                                        throw failure;
                                    }))
                    .isSameAs(failure);
            assertThat(first.events()).containsExactly("DATA", "MODEL", "timeout");
            assertThat(second.events()).isEmpty();
        }
        assertThat(OperationContext.current()).isNull();
    }

    @Test
    void diagnosticFailureNeverChangesTaskResult() {
        try (var binding = OperationContext.bind(new Recorder("immutable", List.of()))) {
            OperationContext.outcome(Outcome.EMPTY);
            assertThat(OperationContext.measure(Stage.EXECUTE, () -> 28)).isEqualTo(28);
            var failure = new BiException(ErrorCode.QUERY_TIMEOUT, "超时");
            assertThatThrownBy(() ->
                            OperationContext.measure(
                                    Stage.EXECUTE,
                                    () -> {
                                        throw failure;
                                    }))
                    .isSameAs(failure);
        }
    }
}

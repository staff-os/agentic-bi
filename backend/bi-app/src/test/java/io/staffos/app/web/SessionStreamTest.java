package io.staffos.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.SessionEvent;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class SessionStreamTest {
    private static SessionEvent event(long seq, String type) {
        return new SessionEvent("sid", seq, type, Map.of(), Instant.EPOCH);
    }

    @Test
    void oldStreamDisconnectsDuringIntentAndCannotDispatchTheRequestAgain() {
        var emitter = new DisconnectedEmitter();
        var output = new SessionController.StreamOutput(emitter);
        var cleanup = new ArrayList<String>();
        output.onClose(() -> cleanup.add("unsubscribe"));
        output.event(event(6, "intent"));
        output.onClose(() -> cleanup.add("cancel heartbeat"));
        output.ping();
        output.event(event(7, "answer"));
        output.close();
        assertThat(emitter.attempts).isOne();
        assertThat(cleanup).containsExactly("unsubscribe", "cancel heartbeat");
    }

    @Test
    void heartbeatAfterContainerErrorStopsOnlyItsOwnStream() {
        var emitter = new DisconnectedEmitter();
        emitter.alreadyClosed = true;
        var output = new SessionController.StreamOutput(emitter);
        var cleanup = new ArrayList<String>();
        output.onClose(() -> cleanup.add("unsubscribe"));
        output.ping();
        output.ping();
        output.close();
        assertThat(emitter.attempts).isOne();
        assertThat(cleanup).containsExactly("unsubscribe");
    }

    private static final class DisconnectedEmitter extends SseEmitter {
        private int attempts;
        private boolean alreadyClosed;

        @Override
        public void send(SseEventBuilder data) throws IOException {
            attempts++;
            if (alreadyClosed) {
                throw new IllegalStateException("异步请求已结束");
            }
            throw new IOException("客户端已断开");
        }

        @Override
        public void completeWithError(Throwable ex) {
            throw new AssertionError("写入失败后不得再次派发错误", ex);
        }

        @Override
        public void complete() {
            throw new AssertionError("容器已结束请求，不得再次完成");
        }
    }

    @Test
    void liveEventsWaitForHistoryAndOverlappingReplayIsDeduplicated() {
        var types = new ArrayList<String>();
        var feed = new SessionController.OrderedEvents(0, e -> types.add(e.type()));
        feed.accept(event(2, "intent"));
        feed.accept(event(3, "dialogue"));
        assertThat(types).isEmpty();
        feed.accept(event(1, "user_message"));
        feed.accept(event(2, "intent"));
        feed.accept(event(3, "dialogue"));
        feed.accept(event(4, "turn_done"));
        assertThat(types).containsExactly("user_message", "intent", "dialogue", "turn_done");
    }

    @Test
    void resumeFromLastEventIdKeepsBothPartsOfMixedAnswer() {
        var types = new ArrayList<String>();
        var feed = new SessionController.OrderedEvents(2, e -> types.add(e.type()));
        feed.accept(event(5, "turn_done"));
        feed.accept(event(2, "intent"));
        feed.accept(event(4, "answer"));
        feed.accept(event(3, "dialogue"));
        assertThat(types).containsExactly("dialogue", "answer", "turn_done");
    }
}

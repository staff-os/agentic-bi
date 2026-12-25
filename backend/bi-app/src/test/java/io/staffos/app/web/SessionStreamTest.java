package io.staffos.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.SessionEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SessionStreamTest {
    private static SessionEvent event(long seq, String type) {
        return new SessionEvent("sid", seq, type, Map.of(), Instant.EPOCH);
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

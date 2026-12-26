package io.staffos.app.web;

import io.staffos.governance.security.CurrentScope;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxService;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own messages from subscriptions, alerts and the platform. */
@RestController
@RequestMapping("/api/v1/inbox")
public class InboxController {
    private final InboxService service;

    public InboxController(InboxService service) {
        this.service = service;
    }

    /**
     * How many messages are unread.
     *
     * @param count unread messages
     */
    public record UnreadCount(int count) {}

    /**
     * How many messages were marked read.
     *
     * @param marked messages marked
     */
    public record MarkedCount(int marked) {}

    @GetMapping
    public List<InboxMessage> listInbox(
            @RequestParam(required = false) InboxMessage.@Nullable Kind kind,
            @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return service.list(CurrentScope.get(), kind, unreadOnly);
    }

    @GetMapping("/unread")
    public UnreadCount unreadInbox() {
        return new UnreadCount(service.unread(CurrentScope.get()));
    }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void readInboxMessage(@PathVariable String id) {
        service.read(CurrentScope.get(), id);
    }

    @PostMapping("/{id}/unread")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markInboxMessageUnread(@PathVariable String id) {
        service.markUnread(CurrentScope.get(), id);
    }

    @PostMapping("/read-all")
    public MarkedCount readAllInbox() {
        return new MarkedCount(service.readAll(CurrentScope.get()));
    }
}

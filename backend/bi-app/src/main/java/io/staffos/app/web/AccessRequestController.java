package io.staffos.app.web;

import io.staffos.app.store.AccessRequests;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/permissions/requests")
public class AccessRequestController {
    private final AccessRequests requests;

    public AccessRequestController(AccessRequests requests) {
        this.requests = requests;
    }

    @GetMapping("/options")
    public List<AccessRequests.Option> groupOptions() {
        return requests.options(CurrentScope.get());
    }

    @GetMapping
    public List<AccessRequests.Request> accessRequests(
            @RequestParam(defaultValue = "false") boolean review) {
        return requests.list(CurrentScope.get(), review);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("permission.request")
    public void submitAccessRequest(@RequestBody AccessRequests.Submission submission) {
        requests.submit(CurrentScope.get(), submission);
    }

    @PostMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("permission.decide")
    public void decideAccessRequest(@PathVariable String id, @RequestParam boolean approve) {
        requests.decide(CurrentScope.get(), id, approve);
    }
}

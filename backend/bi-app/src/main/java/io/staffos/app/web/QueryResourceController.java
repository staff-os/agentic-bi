package io.staffos.app.web;

import io.staffos.app.diagnostics.QueryResources;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/diagnostics/resources")
public class QueryResourceController {
    private final QueryResources resources;

    public QueryResourceController(QueryResources resources) {
        this.resources = resources;
    }

    @GetMapping
    @Audited(value = "resources.read", async = true)
    public QueryResources.ResourceSnapshot queryResourceSnapshot() {
        return resources.read(CurrentScope.get());
    }

    @PostMapping("/{ticket}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("resources.cancel")
    public void cancelQueryTicket(@PathVariable UUID ticket) {
        resources.cancel(CurrentScope.get(), ticket);
    }
}

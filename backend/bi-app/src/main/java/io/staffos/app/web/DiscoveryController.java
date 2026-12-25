package io.staffos.app.web;

import io.staffos.app.intelligence.Discovery;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/semantic")
public class DiscoveryController {
    private final Discovery service;

    public DiscoveryController(Discovery service) {
        this.service = service;
    }

    @GetMapping("/discover")
    public Discovery.Matches discover(@RequestParam String q) {
        return service.search(CurrentScope.get(), q);
    }

    @GetMapping("/metrics/{key}/graph")
    public Discovery.Neighborhood graph(
            @PathVariable String key, @RequestParam(defaultValue = "1") int depth) {
        return service.neighborhood(CurrentScope.get(), key, depth);
    }
}

package io.staffos.app.web;

import io.staffos.app.intelligence.SeriesService;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/analysis/series")
public class SeriesController {
    private final SeriesService service;

    public SeriesController(SeriesService service) {
        this.service = service;
    }

    @GetMapping
    public Map<String, Boolean> availability() {
        return Map.of("enabled", true);
    }

    @Audited("analysis.series")
    @PostMapping
    public SeriesService.SeriesResult analyze(@RequestBody SeriesService.SeriesRequest request) {
        return service.run(request, CurrentScope.get());
    }
}

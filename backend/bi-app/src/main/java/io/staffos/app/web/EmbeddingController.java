package io.staffos.app.web;

import io.staffos.app.intelligence.EmbeddingSettings;
import io.staffos.app.intelligence.EmbeddingSettings.EmbeddingDraft;
import io.staffos.app.intelligence.EmbeddingSettings.EmbeddingProbe;
import io.staffos.app.intelligence.EmbeddingSettings.EmbeddingView;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/models/embedding")
public class EmbeddingController {
    private final EmbeddingSettings settings;

    public EmbeddingController(EmbeddingSettings settings) {
        this.settings = settings;
    }

    @GetMapping
    public EmbeddingView embeddingSettings() {
        return settings.get(CurrentScope.get());
    }

    @PostMapping("/test")
    @Audited("embedding.test")
    public EmbeddingProbe testEmbedding(
            @RequestParam long revision, @RequestBody EmbeddingDraft draft) {
        return settings.test(CurrentScope.get(), revision, draft);
    }

    @PutMapping
    @Audited("embedding.save")
    public EmbeddingView saveEmbedding(
            @RequestParam long revision, @RequestBody EmbeddingDraft draft) {
        return settings.save(CurrentScope.get(), revision, draft);
    }

    @DeleteMapping
    @Audited("embedding.reset")
    public EmbeddingView resetEmbedding(@RequestParam long revision) {
        return settings.reset(CurrentScope.get(), revision);
    }
}

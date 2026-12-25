package io.staffos.app.web;

import io.staffos.common.Hashing;
import io.swagger.v3.oas.annotations.Hidden;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Serves the declarative StaffOS product manifest for automatic discovery and verification. */
@Hidden
@RestController
public class StaffosManifestController {
    private static final MediaType YAML =
            MediaType.parseMediaType("application/yaml;charset=UTF-8");
    private final String manifest;
    private final String sha256;

    public StaffosManifestController() throws IOException {
        ClassPathResource resource = new ClassPathResource("staffos/product-manifest.yaml");
        try (InputStream in = resource.getInputStream()) {
            this.manifest = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        this.sha256 = Hashing.sha256(this.manifest);
    }

    @GetMapping(value = "/.well-known/staffos-manifest.yaml", produces = "application/yaml")
    public ResponseEntity<String> manifest() {
        return ResponseEntity.ok()
                .contentType(YAML)
                .header("X-Manifest-Sha256", sha256)
                .body(manifest);
    }
}

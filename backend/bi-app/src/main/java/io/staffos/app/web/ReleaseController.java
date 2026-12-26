package io.staffos.app.web;

import io.staffos.app.intelligence.OntologyBundles.Manifest;
import io.staffos.app.intelligence.OntologyEffect;
import io.staffos.app.intelligence.OntologyGovernance;
import io.staffos.app.intelligence.OntologyReleases;
import io.staffos.app.intelligence.OntologyReleases.OntologyReleaseView;
import io.staffos.app.intelligence.OntologyReleases.OntologyValidation;
import io.staffos.app.intelligence.ReleaseChecks.OntologyCheckRequest;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ontology")
public class ReleaseController {
    private final OntologyReleases releases;
    private final OntologyGovernance governance;
    private final OntologyEffect effects;

    public ReleaseController(
            OntologyReleases releases, OntologyGovernance governance, OntologyEffect effects) {
        this.releases = releases;
        this.governance = governance;
        this.effects = effects;
    }

    public record RestoreDefinition(long expectedRev, long sourceRev) {}

    @PostMapping("/assets/{id}/restore-draft")
    @Audited("ontology.restore")
    public OntologyGovernance.OntologyDraft restoreDefinition(
            @PathVariable String id, @RequestBody RestoreDefinition request) {
        return governance.restore(
                CurrentScope.get(), id, request.expectedRev(), request.sourceRev());
    }

    @GetMapping("/releases")
    public List<OntologyReleaseView> releases() {
        return releases.list(CurrentScope.get());
    }

    @PostMapping("/bundles")
    @Audited("ontology.bundle")
    public OntologyReleaseView bundle(
            @RequestBody Manifest manifest, @RequestHeader("Idempotency-Key") String key) {
        return releases.create(CurrentScope.get(), manifest, key);
    }

    @PostMapping("/releases/{id}/validate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Audited("ontology.check")
    public OntologyValidation checkRelease(
            @PathVariable String id,
            @RequestBody OntologyCheckRequest request,
            @RequestHeader("Idempotency-Key") String key) {
        return releases.validate(CurrentScope.get(), id, request, key);
    }

    @PostMapping("/releases/{id}/decide")
    @Audited("ontology.decide")
    public OntologyReleaseView decideRelease(
            @PathVariable String id, @RequestBody OntologyReleases.OntologyDecision decision) {
        return releases.decide(CurrentScope.get(), id, decision);
    }

    @GetMapping("/validations/{id}")
    public OntologyValidation validation(@PathVariable String id) {
        return releases.validation(CurrentScope.get(), id);
    }

    @PostMapping("/validations/{id}/cancel")
    @Audited("ontology.cancel")
    public OntologyValidation cancelValidation(@PathVariable String id) {
        return releases.cancel(CurrentScope.get(), id);
    }

    @GetMapping("/releases/{id}/outcomes")
    public OntologyEffect.Outcomes outcomes(@PathVariable String id) {
        return effects.outcomes(CurrentScope.get(), id);
    }

    @PostMapping("/sample-reviews")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("ontology.sample")
    public void sampleReview(@RequestBody OntologyEffect.SampleReview review) {
        effects.review(CurrentScope.get(), review);
    }

    @GetMapping("/mode")
    public OntologyEffect.OntologySetting ontologyMode() {
        return effects.setting(CurrentScope.get());
    }

    @PutMapping("/mode")
    @Audited("ontology.mode")
    public OntologyEffect.OntologySetting setOntologyMode(
            @RequestBody OntologyEffect.OntologyModeChange change) {
        return effects.change(CurrentScope.get(), change);
    }
}

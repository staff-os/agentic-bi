package io.staffos.app.web;

import io.staffos.app.intelligence.OntologyAdvice;
import io.staffos.app.intelligence.OntologyCatalog;
import io.staffos.app.intelligence.OntologyGovernance;
import io.staffos.app.intelligence.OntologyGovernance.OntologyChange;
import io.staffos.app.intelligence.OntologyGovernance.OntologyDraft;
import io.staffos.app.intelligence.OntologyGovernance.OntologyEdit;
import io.staffos.app.intelligence.OntologyGovernance.State;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.semantic.model.OntologyAsset;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 业务对象治理入口。目录发布不执行数仓查询。 */
@RestController
@RequestMapping("/api/v1/ontology")
public class OntologyController {
    private final OntologyGovernance service;

    private final OntologyAdvice advice;

    public OntologyController(OntologyGovernance service, OntologyAdvice advice) {
        this.advice = advice;
        this.service = service;
    }

    @GetMapping("/catalog")
    public OntologyCatalog ontologyCatalog() {
        return service.catalog(CurrentScope.get());
    }

    @GetMapping("/assets/{id}")
    public OntologyAsset ontologyAsset(
            @PathVariable String id, @RequestParam(required = false) @Nullable Long rev) {
        return service.asset(CurrentScope.get(), id, rev);
    }

    @PostMapping("/datasets/{key}/suggestions")
    public List<OntologyAdvice.Candidate> suggestObjects(@PathVariable String key) {
        return advice.suggestions(CurrentScope.get(), key, 0, true);
    }

    @PostMapping("/datasets/{key}/adopt")
    @Audited("ontology.object-draft")
    public OntologyAdvice.Adopted adoptObject(
            @PathVariable String key, @RequestBody OntologyAdvice.AdoptionRequest request) {
        return advice.adopt(CurrentScope.get(), key, true, request);
    }

    @PostMapping("/drafts/{id}/suggestions")
    public List<OntologyAdvice.Candidate> suggestBindings(
            @PathVariable String id, @RequestBody OntologyAdvice.AdviceRequest request) {
        return advice.suggestions(CurrentScope.get(), id, request.rev(), false);
    }

    @PostMapping("/drafts/{id}/adopt")
    @Audited("ontology.adopt")
    public OntologyAdvice.Adopted adoptBinding(
            @PathVariable String id, @RequestBody OntologyAdvice.AdoptionRequest request) {
        return advice.adopt(CurrentScope.get(), id, false, request);
    }

    @PostMapping("/drafts")
    @Audited("ontology.create")
    public OntologyDraft createDefinition(@RequestBody OntologyEdit edit) {
        return service.save(CurrentScope.get(), null, edit);
    }

    @PutMapping("/drafts/{id}")
    @Audited("ontology.edit")
    public OntologyDraft editDefinition(@PathVariable String id, @RequestBody OntologyEdit edit) {
        return service.save(CurrentScope.get(), id, edit);
    }

    @PostMapping("/bundles/{id}/validate")
    @Audited("ontology.validate")
    public OntologyDraft validateDefinition(
            @PathVariable String id, @RequestBody OntologyChange change) {
        return service.transition(CurrentScope.get(), id, change, State.REVIEWABLE);
    }

    @PostMapping("/bundles/{id}/submit")
    @Audited("ontology.submit")
    public OntologyDraft submitDefinition(
            @PathVariable String id, @RequestBody OntologyChange change) {
        return service.transition(CurrentScope.get(), id, change, State.SUBMITTED);
    }

    @PostMapping("/bundles/{id}/review")
    @Audited("ontology.review")
    public OntologyDraft reviewDefinition(
            @PathVariable String id, @RequestBody OntologyChange change) {
        if (change.approved() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择通过或退回");
        }
        return service.transition(
                CurrentScope.get(),
                id,
                change,
                Boolean.TRUE.equals(change.approved()) ? State.APPROVED : State.REJECTED);
    }

    @PostMapping("/bundles/{id}/publish")
    @Audited("ontology.publish")
    public OntologyDraft publishDefinition(
            @PathVariable String id, @RequestBody OntologyChange change) {
        return service.transition(CurrentScope.get(), id, change, State.PUBLISHED);
    }
}

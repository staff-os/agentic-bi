package io.staffos.app.web;

import io.staffos.app.intelligence.OntologyEnrichmentService;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.query.protocol.SemanticQueryDifference.DifferenceSummary;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Semantic ontology enrichment feedback endpoints (P2 query-difference flywheel). */
@RestController
@RequestMapping("/api/v1/semantic")
public class OntologyEnrichmentController {
    private final OntologyEnrichmentService enrichment;

    public OntologyEnrichmentController(OntologyEnrichmentService enrichment) {
        this.enrichment = enrichment;
    }

    @PostMapping("/query-differences")
    @Audited("semantic.record-query-diff")
    public DifferenceSummary recordQueryDifference(
            @RequestBody OntologyEnrichmentService.QueryDifferenceRequest request) {
        Scope scope = CurrentScope.get();
        return enrichment.recordQueryDifference(scope, request);
    }

    @GetMapping("/query-differences")
    public List<OntologyEnrichmentService.DifferenceItem> listQueryDifferences(
            @RequestParam(defaultValue = "90") int days,
            @RequestParam(defaultValue = "30") int limit) {
        Scope scope = CurrentScope.get();
        return enrichment.listDifferencePatterns(scope, days, limit);
    }

    @PostMapping("/query-differences/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("semantic.review-query-diff")
    public void reviewQueryDifference(
            @RequestBody OntologyEnrichmentService.DifferenceReviewRequest request) {
        enrichment.reviewDifference(CurrentScope.get(), request);
    }

    @GetMapping("/query-differences/reviews")
    public List<OntologyEnrichmentService.DifferenceReview> listQueryDifferenceReviews() {
        return enrichment.listDifferenceReviews(CurrentScope.get());
    }
}

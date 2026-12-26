package io.staffos.app.web;

import io.staffos.app.store.QualityPolicies;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.quality.QualityPolicy;
import io.staffos.quality.QualityRule;
import io.staffos.quality.QualityService;
import io.staffos.quality.QualityService.DatasetQuality;
import io.staffos.quality.QualityService.QualitySummary;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Data quality checks of published datasets, for data stewards. */
@RestController
@RequestMapping("/api/v1/quality/datasets")
public class QualityController {
    private final QualityService quality;

    private final QualityPolicies policies;

    public QualityController(QualityService quality, QualityPolicies policies) {
        this.policies = policies;
        this.quality = quality;
    }

    @GetMapping
    public List<QualitySummary> listQuality() {
        return quality.list(steward().tenant());
    }

    @GetMapping("/{key}")
    public DatasetQuality getQuality(@PathVariable String key) {
        return quality.get(steward(), key);
    }

    /** Sets what is checked; an enabled rule is checked at once. */
    @PutMapping("/{key}")
    @Audited("quality.update")
    public DatasetQuality saveQuality(@PathVariable String key, @RequestBody QualityRule rule) {
        var scope = steward();
        policies.requireRuleEditor(scope, key);
        return quality.save(scope, key, rule);
    }

    @PostMapping("/{key}/check")
    @Audited("quality.check")
    public DatasetQuality checkQuality(@PathVariable String key) {
        return quality.check(steward(), key);
    }

    @GetMapping("/{key}/policy")
    public QualityPolicy getQualityPolicy(@PathVariable String key) {
        return policies.policy(steward(), key);
    }

    @PutMapping("/{key}/policy")
    @Audited("quality.policy")
    public QualityPolicy updateQualityPolicy(
            @PathVariable String key, @RequestBody QualityPolicies.PolicyChange change) {
        return policies.update(steward(), key, change);
    }

    private static Scope steward() {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return scope;
    }
}

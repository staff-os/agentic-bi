package io.staffos.app.web;

import io.staffos.app.intelligence.DatabasePlans;
import io.staffos.app.intelligence.ModelingPlan;
import io.staffos.app.intelligence.ModelingPlan.ApplyPlan;
import io.staffos.app.intelligence.ModelingPlan.ModelingCatalog;
import io.staffos.app.intelligence.ModelingPlan.StartPlan;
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

/** 同源整库分析、审核和批量草稿接口。所有写入均不发布。 */
@RestController
@RequestMapping("/api/v1/modeling")
public class ModelingPlanController {
    private final DatabasePlans plans;

    public ModelingPlanController(DatabasePlans plans) {
        this.plans = plans;
    }

    @GetMapping("/catalog")
    public ModelingCatalog modelingCatalog(@RequestParam String dataSource) {
        return plans.catalog(CurrentScope.get(), dataSource);
    }

    @GetMapping("/plans")
    public List<ModelingPlan> recentPlans() {
        return plans.recent(CurrentScope.get());
    }

    @GetMapping("/plans/{id}")
    public ModelingPlan modelingPlan(@PathVariable String id) {
        return plans.get(CurrentScope.get(), id);
    }

    @PostMapping("/plans")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Audited("modeling.analyze")
    public ModelingPlan analyzeDatabase(@RequestBody StartPlan request) {
        return plans.start(CurrentScope.get(), request);
    }

    @PostMapping("/plans/{id}/cancel")
    @Audited("modeling.cancel")
    public ModelingPlan cancelModeling(@PathVariable String id) {
        return plans.cancel(CurrentScope.get(), id);
    }

    @PostMapping("/plans/{id}/resume")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Audited("modeling.resume")
    public ModelingPlan resumeModeling(@PathVariable String id) {
        return plans.resume(CurrentScope.get(), id);
    }

    @PostMapping("/plans/{id}/apply")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Audited("modeling.apply")
    public ModelingPlan applyModeling(@PathVariable String id, @RequestBody ApplyPlan selection) {
        return plans.apply(CurrentScope.get(), id, selection);
    }
}

package io.staffos.app.web;

import io.staffos.app.diagnostics.ModelBudget;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/diagnostics/budget")
public class BudgetController {
    private final ModelBudget budget;

    public BudgetController(ModelBudget budget) {
        this.budget = budget;
    }

    @GetMapping
    @Audited(value = "budget.read", async = true)
    public ModelBudget.BudgetSummary modelBudget() {
        return budget.current(CurrentScope.get());
    }

    @PutMapping
    @Audited("budget.change")
    public ModelBudget.BudgetSummary changeModelBudget(
            @RequestBody @Valid ModelBudget.BudgetPolicy draft) {
        return budget.update(CurrentScope.get(), draft);
    }
}

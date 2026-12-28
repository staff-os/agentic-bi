package io.staffos.app.web;

import io.staffos.app.diagnostics.ModelReport;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 模型版本对照与估价，仅租户管理员可见。 */
@RestController
@RequestMapping("/api/v1/diagnostics/models")
public class ModelOperationsController {
    private final ModelReport report;

    public ModelOperationsController(ModelReport report) {
        this.report = report;
    }

    @GetMapping
    @Audited(value = "model.operations.read", async = true)
    public ModelReport.ModelOperationsReport modelOperations(
            @RequestParam(defaultValue = "24") int hours) {
        return report.overview(CurrentScope.get(), hours);
    }

    public record ModelPriceInput(
            @NotNull @Pattern(regexp = "[a-f0-9]{64}") String versionKey,
            @NotNull @Min(0) Long revision,
            @NotNull @DecimalMin("0") @Digits(integer = 10, fraction = 6) BigDecimal inputRate,
            @NotNull @DecimalMin("0") @Digits(integer = 10, fraction = 6) BigDecimal outputRate) {}

    @PutMapping("/prices")
    @Audited("model.price.change")
    public ModelReport.ModelPrice setModelPrice(@Valid @RequestBody ModelPriceInput price) {
        return report.update(
                CurrentScope.get(),
                price.versionKey(),
                price.revision(),
                price.inputRate(),
                price.outputRate());
    }
}

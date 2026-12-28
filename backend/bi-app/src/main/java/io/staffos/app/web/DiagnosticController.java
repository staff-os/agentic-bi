package io.staffos.app.web;

import io.staffos.app.diagnostics.Diagnostics;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 按一次提交的编号查询，不提供会话内容或资产名称。 */
@RestController
@RequestMapping("/api/v1/diagnostics/operations")
public class DiagnosticController {
    private final Diagnostics diagnostics;

    public DiagnosticController(Diagnostics diagnostics) {
        this.diagnostics = diagnostics;
    }

    @Audited(value = "diagnostics.read", async = true)
    @GetMapping("/{id}")
    public Diagnostics.DiagnosticSummary operation(@PathVariable java.util.UUID id) {
        return diagnostics.read(CurrentScope.get(), id.toString());
    }

    public record Receipt(
            @Min(1) long seq,
            @NotNull @Pattern(regexp = "received|rendered|failed") String kind,
            @NotNull @Pattern(regexp = "live|recovery") String mode,
            @Min(0) @Max(3600000) @Nullable Long firstMs,
            @Min(0) @Max(3600000) @Nullable Long renderMs) {}

    @PostMapping("/{id}/receipt")
    @org.springframework.web.bind.annotation.ResponseStatus(
            org.springframework.http.HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> receipt(
            @PathVariable java.util.UUID id, @Valid @RequestBody Receipt receipt) {
        diagnostics.receipt(
                CurrentScope.get(),
                id.toString(),
                receipt.seq(),
                receipt.kind(),
                receipt.mode(),
                receipt.firstMs(),
                receipt.renderMs());
        return ResponseEntity.noContent().build();
    }
}

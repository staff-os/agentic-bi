package io.staffos.app.web;

import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.guidance.UsageRuleService;
import io.staffos.semantic.model.UsageRule;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** What the tenant tells the readers of its figures; for data stewards and admins. */
@RestController
@RequestMapping("/api/v1/semantic/rules")
public class UsageRuleController {
  private final UsageRuleService rules;

  public UsageRuleController(UsageRuleService rules) {
    this.rules = rules;
  }

  /**
   * A usage rule to save.
   *
   * @param text what to tell the reader
   * @param metrics metric keys it is about
   * @param dimensions dimension keys it is about, as a split or a filter
   * @param from first day of the data it is about; open when absent
   * @param to last day of the data it is about; open when absent
   * @param level NOTE, WARN or BLOCK
   */
  public record UsageRuleRequest(
      @NotBlank @Size(max = UsageRuleService.MAX_TEXT) String text,
      @Nullable List<@NotBlank String> metrics,
      @Nullable List<@NotBlank String> dimensions,
      @Nullable LocalDate from,
      @Nullable LocalDate to,
      UsageRule.@NotNull Level level) {
    UsageRuleService.Draft draft() {
      return new UsageRuleService.Draft(
          text,
          metrics == null ? List.of() : metrics,
          dimensions == null ? List.of() : dimensions,
          from,
          to,
          level);
    }
  }

  @GetMapping
  public List<UsageRule> list() {
    return rules.list(CurrentScope.get());
  }

  @Audited("rule.create")
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public UsageRule add(@Valid @RequestBody UsageRuleRequest request) {
    return rules.add(request.draft(), CurrentScope.get());
  }

  @Audited("rule.update")
  @PutMapping("/{id}")
  public UsageRule change(@PathVariable String id, @Valid @RequestBody UsageRuleRequest request) {
    return rules.change(id, request.draft(), CurrentScope.get());
  }

  @Audited("rule.delete")
  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void remove(@PathVariable String id) {
    rules.remove(id, CurrentScope.get());
  }
}

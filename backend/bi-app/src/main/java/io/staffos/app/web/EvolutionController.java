package io.staffos.app.web;

import io.staffos.evolution.EvolutionService;
import io.staffos.evolution.SettlementCard;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The steward's review queue of settlement cards. */
@RestController
@RequestMapping("/api/v1/evolution/cards")
public class EvolutionController {
  private final EvolutionService evolution;

  public EvolutionController(EvolutionService evolution) {
    this.evolution = evolution;
  }

  /**
   * A steward's decision.
   *
   * @param note why; required to confirm despite warnings
   */
  public record CardDecision(@Nullable String note) {}

  @GetMapping
  public List<SettlementCard> cards() {
    Access.requireSteward(CurrentScope.get());
    return evolution.cards(CurrentScope.get());
  }

  /** Compares how known questions are read before and after an alias. */
  @Audited("evolution.check")
  @PostMapping("/{id}/check")
  public SettlementCard check(@PathVariable String id) {
    return evolution.check(id, CurrentScope.get());
  }

  @Audited("evolution.confirm")
  @PostMapping("/{id}/confirm")
  public SettlementCard confirm(
      @PathVariable String id, @RequestBody(required = false) @Nullable CardDecision request) {
    return evolution.confirm(id, request == null ? null : request.note(), CurrentScope.get());
  }

  @Audited("evolution.reject")
  @PostMapping("/{id}/reject")
  public SettlementCard reject(
      @PathVariable String id, @RequestBody(required = false) @Nullable CardDecision request) {
    return evolution.reject(id, request == null ? null : request.note(), CurrentScope.get());
  }
}

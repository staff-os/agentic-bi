package io.staffos.app.web;

import io.staffos.evolution.EvolutionService;
import io.staffos.evolution.FeedbackSignals;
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
@RequestMapping("/api/v1/evolution")
public class EvolutionController {
  private final EvolutionService evolution;
  private final FeedbackSignals signals;

  public EvolutionController(EvolutionService evolution, FeedbackSignals signals) {
    this.evolution = evolution;
    this.signals = signals;
  }

  /** Whether cards and complaints pile up. */
  @GetMapping("/signals")
  public FeedbackSignals.Signals signals() {
    return signals.read(CurrentScope.get());
  }

  /**
   * A steward's decision.
   *
   * @param note why; required to confirm despite warnings
   */
  public record CardDecision(@Nullable String note) {}

  @GetMapping("/cards")
  public List<SettlementCard> cards() {
    Access.requireSteward(CurrentScope.get());
    return evolution.cards(CurrentScope.get());
  }

  /** Compares how known questions are read before and after an alias. */
  @Audited("evolution.check")
  @PostMapping("/cards/{id}/check")
  public SettlementCard check(@PathVariable String id) {
    return evolution.check(id, CurrentScope.get());
  }

  @Audited("evolution.confirm")
  @PostMapping("/cards/{id}/confirm")
  public SettlementCard confirm(
      @PathVariable String id, @RequestBody(required = false) @Nullable CardDecision request) {
    return evolution.confirm(id, request == null ? null : request.note(), CurrentScope.get());
  }

  @Audited("evolution.reject")
  @PostMapping("/cards/{id}/reject")
  public SettlementCard reject(
      @PathVariable String id, @RequestBody(required = false) @Nullable CardDecision request) {
    return evolution.reject(id, request == null ? null : request.note(), CurrentScope.get());
  }

  /** Words in use that the catalog itself does not have. */
  @GetMapping("/words")
  public List<EvolutionService.Word> words() {
    return evolution.words(CurrentScope.get());
  }

  /** Takes a word back; questions are read as before it. */
  @Audited("evolution.revoke")
  @PostMapping("/cards/{id}/revoke")
  public SettlementCard revoke(
      @PathVariable String id, @RequestBody(required = false) @Nullable CardDecision request) {
    return evolution.revoke(id, request == null ? null : request.note(), CurrentScope.get());
  }

  /** Lets every tenant use a word; platform administrators only. */
  @Audited("evolution.share")
  @PostMapping("/cards/{id}/share")
  public SettlementCard share(@PathVariable String id) {
    return evolution.share(id, CurrentScope.get());
  }
}

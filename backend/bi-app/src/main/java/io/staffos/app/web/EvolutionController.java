package io.staffos.app.web;

import io.staffos.evolution.EvolutionService;
import io.staffos.evolution.SettlementCard;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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

    @GetMapping
    public List<SettlementCard> cards() {
        Access.requireSteward(CurrentScope.get());
        return evolution.cards(CurrentScope.get());
    }

    /** 提交评审和更新卡片一起成功或一起撤销，避免留下没有卡片对应的口径草稿。 */
    @Transactional
    @Audited("evolution.confirm")
    @PostMapping("/{id}/confirm")
    public SettlementCard confirm(@PathVariable String id) {
        return evolution.confirm(id, CurrentScope.get());
    }

    @Audited("evolution.activate")
    @PostMapping("/{id}/activate")
    public SettlementCard activate(@PathVariable String id) {
        return evolution.activate(id, CurrentScope.get());
    }

    @Audited("evolution.rollback")
    @PostMapping("/{id}/rollback")
    public SettlementCard rollback(@PathVariable String id) {
        return evolution.rollback(id, CurrentScope.get());
    }

    @Audited("evolution.reject")
    @PostMapping("/{id}/reject")
    public SettlementCard reject(@PathVariable String id) {
        return evolution.reject(id, CurrentScope.get());
    }
}

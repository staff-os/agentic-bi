package io.staffos.app.config;

import io.staffos.common.Scope;
import io.staffos.evolution.CheckReport;
import io.staffos.evolution.SemanticCheck;
import io.staffos.modeling.DescriptionDrafts.Checked;
import io.staffos.modeling.DescriptionDrafts.WordCheck;
import io.staffos.semantic.model.BusinessTerm;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.TermConflicts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks drafted synonyms like settlement cards: against the names in use, then against the
 * questions whose right reading is known. All of them are read at once; only when that breaks a
 * question is each read on its own to find the cause.
 */
final class DraftWordCheck implements WordCheck {
  private final SemanticCheck questions;

  DraftWordCheck(SemanticCheck questions) {
    this.questions = questions;
  }

  @Override
  public List<Checked> check(SemanticModel candidate, List<BusinessTerm> terms, Scope steward) {
    Map<String, TermConflicts.Findings> names = new HashMap<>();
    List<BusinessTerm> free = new ArrayList<>();
    SemanticModel all = candidate;
    for (BusinessTerm t : terms) {
      TermConflicts.Findings f = TermConflicts.of(all.forTenant(steward.tenant()), t, steward);
      names.put(t.id(), f);
      if (f.blockers().isEmpty()) {
        free.add(t);
        all = all.toBuilder().putTerm(t).build();
      }
    }
    boolean safe = free.isEmpty() || blockers(candidate, all, "", steward).isEmpty();
    List<Checked> out = new ArrayList<>();
    for (BusinessTerm t : terms) {
      TermConflicts.Findings f = names.getOrDefault(t.id(), none());
      List<String> blockers = f.blockers();
      if (blockers.isEmpty() && !safe) {
        SemanticModel one = candidate.toBuilder().putTerm(t).build();
        blockers = blockers(candidate, one, t.text(), steward);
      }
      out.add(new Checked(blockers, f.warnings()));
    }
    return out;
  }

  private List<String> blockers(
      SemanticModel before, SemanticModel after, String words, Scope steward) {
    CheckReport r = questions.run(before, after, words, null, steward);
    return r.blockers();
  }

  private static TermConflicts.Findings none() {
    return new TermConflicts.Findings(List.of(), List.of());
  }
}

package io.aibi.query.acl;

import io.aibi.common.BiException;
import io.aibi.common.ErrorCode;
import io.aibi.common.Hashing;
import io.aibi.common.Scope;
import io.aibi.semantic.model.Dataset;
import io.aibi.semantic.model.Dataset.DatasetField;
import io.aibi.semantic.model.PhysicalTable;
import io.aibi.semantic.model.RowPolicy;
import io.aibi.semantic.model.SemanticModel;
import io.aibi.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One permission engine for compiled semantic queries and for SQL submitted to the gateway, so
 * neither path can see more than the other. Rules: objects of domains the user cannot see are
 * denied; fields above the user's clearance are denied; row policies add predicates; a user without
 * values for a policy attribute sees no rows (closed by default); admins bypass row policies.
 */
public final class PermissionEngine {

  /**
   * A row predicate on one dataset field.
   *
   * @param field dataset field
   * @param values allowed values; empty means no rows
   */
  public record RowPredicate(DatasetField field, List<String> values) {}

  /** Denies access when the domain is not visible. */
  public void requireDomain(SemanticModel model, String domain, Scope scope, String what) {
    if (!SemanticSearch.visible(model, domain, scope)) {
      throw new BiException(
          ErrorCode.PERMISSION_DENIED, "No access to " + what, Map.of("object", what));
    }
  }

  /** Denies access when the field is above the user's clearance. */
  public void requireField(Dataset ds, DatasetField f, Scope scope) {
    if (f.sensitivity() > scope.clearance()) {
      throw new BiException(
          ErrorCode.PERMISSION_DENIED,
          "No access to field " + f.key() + " of " + ds.key(),
          Map.of("field", f.key(), "dataset", ds.key(), "sensitivity", f.sensitivity()));
    }
  }

  /** Row predicates that apply to a dataset for this user. */
  public List<RowPredicate> rowPredicates(SemanticModel model, Dataset ds, Scope scope) {
    List<RowPredicate> out = new ArrayList<>();
    if (scope.isAdmin()) {
      return out;
    }
    for (RowPolicy p : model.rowPolicies()) {
      Optional<DatasetField> f = ds.fieldForDimension(p.dimension());
      f.ifPresent(field -> out.add(new RowPredicate(field, scope.attribute(p.attribute()))));
    }
    return out;
  }

  /**
   * Row predicate templates for a physical table, rendered with escaped literals. The gateway wraps
   * the table in a view with these predicates.
   */
  public List<String> tablePredicates(SemanticModel model, PhysicalTable table, Scope scope) {
    List<String> out = new ArrayList<>();
    if (scope.isAdmin()) {
      return out;
    }
    for (RowPolicy p : model.rowPolicies()) {
      String template = table.rowPolicies().get(p.attribute());
      if (template == null) {
        continue;
      }
      List<String> values = scope.attribute(p.attribute());
      if (values.isEmpty()) {
        out.add("1 = 0");
      } else {
        StringBuilder lits = new StringBuilder();
        for (String v : values) {
          if (lits.length() > 0) {
            lits.append(", ");
          }
          lits.append('\'').append(v.replace("'", "''")).append('\'');
        }
        out.add(template.replace(":values", lits));
      }
    }
    return out;
  }

  /** Hash of everything that decides what this user may see under this model version. */
  public String fingerprint(SemanticModel model, Scope scope) {
    return Hashing.shortSha256(scope.permissionFingerprint() + "|" + model.rowPolicies());
  }
}

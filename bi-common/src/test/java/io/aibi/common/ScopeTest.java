package io.aibi.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ScopeTest {

  private static Scope scope(Map<String, List<String>> attrs, Set<String> roles) {
    return new Scope("t1", "w1", "u1", roles, attrs, 1);
  }

  @Test
  void fingerprintChangesWithAttributesAndRoles() {
    Scope east = scope(Map.of("area", List.of("华东")), Set.of("analyst"));
    Scope south = scope(Map.of("area", List.of("华南")), Set.of("analyst"));
    Scope admin = scope(Map.of("area", List.of("华东")), Set.of("analyst", "admin"));
    assertThat(east.permissionFingerprint()).isNotEqualTo(south.permissionFingerprint());
    assertThat(east.permissionFingerprint()).isNotEqualTo(admin.permissionFingerprint());
    assertThat(east.permissionFingerprint())
        .isEqualTo(scope(Map.of("area", List.of("华东")), Set.of("analyst")).permissionFingerprint());
  }

  @Test
  void attributeDefaultsToEmptyAndRolesAreChecked() {
    Scope s = scope(Map.of(), Set.of("admin"));
    assertThat(s.attribute("area")).isEmpty();
    assertThat(s.isAdmin()).isTrue();
    assertThat(s.hasRole(Scope.DATA_STEWARD)).isFalse();
  }

  @Test
  void exceptionCarriesCodeAndImmutableDetails() {
    BiException e =
        new BiException(ErrorCode.AMBIGUOUS_FIELD, "x", Map.of("candidates", List.of("a")));
    assertThat(e.code().httpStatus()).isEqualTo(409);
    assertThat(e.details()).containsKey("candidates");
    assertThatThrownBy(() -> e.details().put("k", "v"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void hashingAndIdsAreStable() {
    assertThat(Hashing.sha256("abc")).hasSize(64).startsWith("ba7816bf");
    assertThat(Hashing.shortSha256("abc")).hasSize(16);
    assertThat(Ids.newId("ses")).startsWith("ses_").hasSize(20);
  }
}

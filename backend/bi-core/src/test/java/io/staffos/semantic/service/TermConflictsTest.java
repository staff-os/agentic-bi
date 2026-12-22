package io.staffos.semantic.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.semantic.DemoModel;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TermConflictsTest {
  private static final SemanticModel MODEL = DemoModel.load();
  private static final Scope SAM = new Scope("t1", "w1", "sam", Set.of(Scope.ADMIN), Map.of(), 3);

  private static TermConflicts.Findings check(String alias) {
    return TermConflicts.ofValueAlias(MODEL, "channel", "直播", alias, SAM);
  }

  @ParameterizedTest
  @ValueSource(strings = {"播", "上周", "同比", "最近", "多少", "渠道", "GMV", "gmv", "线下", "华东"})
  void namesInUseAndReservedWordsAreRefused(String alias) {
    assertThat(check(alias).blockers()).isNotEmpty();
    assertThat(check(alias).warnings()).isEmpty();
  }

  @Test
  void overlapsAreWarnings() {
    assertThat(check("线下渠道店").blockers()).isEmpty();
    assertThat(check("线下渠道店").warnings()).anyMatch(w -> w.contains("包含"));
  }

  @Test
  void newWordsPass() {
    assertThat(check("主播带货").blockers()).isEmpty();
    assertThat(check("主播带货").warnings()).isEmpty();
  }

  @Test
  void namesTheCallerMayNotSeeStayUnnamed() {
    SemanticModel restricted =
        MODEL.toBuilder()
            .domains(
                MODEL.domains().stream()
                    .map(d ->
                        new Domain(d.key(), d.name(), d.owner(), List.of("finance"), d.parent()))
                    .toList())
            .build();
    Scope outsider = new Scope("t1", "w1", "bob", Set.of("analyst"), Map.of(), 1);
    assertThat(TermConflicts.ofValueAlias(restricted, "channel", "直播", "GMV", outsider).blockers())
        .containsExactly("「GMV」已经用于你无权查看的一个名称");
  }
}

package io.aibi.semantic;

import io.aibi.common.Scope;
import io.aibi.semantic.model.SemanticModel;
import io.aibi.semantic.service.SemanticModelLoader;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Loads the bundled demo model for tests. */
public final class DemoModel {
  private DemoModel() {}

  public static SemanticModel load() {
    InputStream in =
        Objects.requireNonNull(
            DemoModel.class.getResourceAsStream("/semantic-demo/trade.yaml"), "demo model");
    return new SemanticModelLoader().load(List.of(in));
  }

  public static Scope analyst(String... areas) {
    return new Scope("t1", "w1", "alice", Set.of("analyst"), Map.of("area", List.of(areas)), 1);
  }

  public static Scope steward() {
    return new Scope("t1", "w1", "sam", Set.of("data_steward"), Map.of(), 2);
  }
}

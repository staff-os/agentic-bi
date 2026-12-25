package io.staffos.query.demo;

import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticModelLoader;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** The bundled demo semantic model and the users the demo and tests sign in as. */
public final class DemoModel {
    private DemoModel() {}

    /** The demo model with business events placed relative to the anchor date. */
    public static SemanticModel load(LocalDate anchor) {
        SemanticModel model;
        try (InputStream in =
                Objects.requireNonNull(
                        DemoModel.class.getResourceAsStream("/semantic-demo/trade.yaml"),
                        "demo model")) {
            model = new SemanticModelLoader().load(List.of(in));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return model.toBuilder()
                .version(model.version())
                .events(DemoWarehouse.events(anchor))
                .build();
    }

    /** An analyst limited to some areas. */
    public static Scope analyst(String user, String... areas) {
        return new Scope("t1", "w1", user, Set.of("analyst"), Map.of("area", List.of(areas)), 1);
    }

    /** An analyst who also sees the supply domain. */
    public static Scope supplyAnalyst(String user, String... areas) {
        return new Scope(
                "t1",
                "w1",
                user,
                Set.of("analyst", "supply_analyst"),
                Map.of("area", List.of(areas)),
                1);
    }

    /** A data steward with clearance 2 and no row limits on the demo areas. */
    public static Scope steward(String user) {
        return new Scope(
                "t1",
                "w1",
                user,
                Set.of("analyst", "data_steward", "supply_analyst"),
                Map.of("area", List.of("华东", "华南", "华北")),
                2);
    }

    /** A guest with clearance 0: sees no money columns. */
    public static Scope guest(String user) {
        return new Scope("t1", "w1", user, Set.of("viewer"), Map.of("area", List.of("华东")), 0);
    }

    /** A tenant administrator: bypasses row policies. */
    public static Scope admin(String user) {
        return new Scope("t1", "w1", user, Set.of(Scope.ADMIN), Map.of(), 3);
    }
}

package io.staffos.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticModelValidator;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** What a tenant publishes exists for that tenant only; the deployed catalog exists for all. */
class TenantViewTest {
    private static final Scope THEIRS_ADMIN =
            new Scope("theirs", "w", "root", Set.of(Scope.ADMIN), Map.of(), 3);
    private static final Scope OURS_ADMIN =
            new Scope("ours", "w", "root", Set.of(Scope.ADMIN), Map.of(), 3);

    private final SemanticModel base = DemoModel.load();

    /** The demo model plus a dataset, dimension, table and metric of the tenant {@code ours}. */
    private SemanticModel model() {
        Dataset trade = base.dataset("ds_trade").orElseThrow();
        Metric gmv = base.metric("gmv").orElseThrow();
        MetricCaliber c = base.caliber("gmv@v2").orElseThrow();
        List<Dataset.DatasetField> fields = new java.util.ArrayList<>(trade.fields());
        fields.replaceAll(f ->
                "channel".equals(f.dimension())
                        ? new Dataset.DatasetField(
                                f.key(),
                                f.expr(),
                                f.dataType(),
                                f.semanticType(),
                                f.sensitivity(),
                                "our_dim",
                                f.description())
                        : f);
        return base.toBuilder()
                .putDimension(
                        new Dimension(
                                "our_dim",
                                "我们的维度",
                                List.of(),
                                trade.domain(),
                                DimensionType.NORMAL,
                                null,
                                List.of()))
                .own(Owned.DIMENSION, "our_dim", "ours")
                .putTable(new PhysicalTable("warehouse", "our_table", "", List.of(), Map.of()))
                .own(Owned.TABLE, "warehouse.our_table", "ours")
                .putDataset(
                        new Dataset(
                                "our_ds",
                                "我们的数据",
                                trade.domain(),
                                trade.type(),
                                trade.grain(),
                                trade.dataSource(),
                                "our_table",
                                trade.baseAlias(),
                                trade.joins(),
                                trade.timeField(),
                                trade.freshnessSla(),
                                fields,
                                null,
                                null,
                                List.of()))
                .own(Owned.DATASET, "our_ds", "ours")
                .putCaliber(
                        new MetricCaliber(
                                "our_gmv@v1",
                                "our_gmv",
                                1,
                                "our_ds",
                                c.aggregation(),
                                null,
                                null,
                                List.of(),
                                c.timeField(),
                                c.additivity(),
                                "",
                                null,
                                null,
                                c.status(),
                                null,
                                null,
                                null,
                                null,
                                null))
                .putMetric(metric(gmv, "our_gmv", "我们的成交额", "our_gmv@v1", List.of()))
                .own(Owned.METRIC, "our_gmv", "ours")
                .build();
    }

    private static Metric metric(
            Metric like, String key, String name, String caliber, List<String> dependsOn) {
        return new Metric(
                key,
                name,
                List.of(),
                "",
                like.domain(),
                like.type(),
                like.unit(),
                like.format(),
                like.polarity(),
                caliber,
                "sam",
                dependsOn,
                null);
    }

    @Test
    void anotherTenantSeesOnlySharedObjects() {
        SemanticModel all = model();
        SemanticModel theirs = all.forTenant("theirs");
        for (var kind : Map.of(Owned.DATASET, "our_ds", Owned.METRIC, "our_gmv").entrySet()) {
            assertThat(all.has(kind.getKey(), kind.getValue())).isTrue();
            assertThat(theirs.has(kind.getKey(), kind.getValue())).isFalse();
        }
        assertThat(theirs.dimension("our_dim")).isEmpty();
        assertThat(theirs.caliber("our_gmv@v1")).isEmpty();
        assertThat(theirs.table("warehouse", "our_table")).isEmpty();
        assertThat(theirs.dataSource("warehouse")).isPresent();
        assertThat(theirs.metrics()).hasSameSizeAs(base.metrics());
        assertThat(theirs.version()).isEqualTo(all.version());
        assertThat(theirs.forTenant("theirs")).isSameAs(theirs);
        assertThat(all.forTenant("theirs")).as("computed once per snapshot").isSameAs(theirs);
        assertThat(theirs.unfiltered()).isSameAs(all);

        SemanticModel ours = all.forTenant("ours");
        assertThat(ours.metric("our_gmv")).isPresent();
        assertThat(ours.table("warehouse", "our_table")).isPresent();
        // Going through one tenant's view never widens to another's.
        assertThat(theirs.forTenant("ours").metric("our_gmv")).isEmpty();
        assertThat(theirs.toBuilder().build().forTenant("ours").metric("our_gmv")).isEmpty();
    }

    @Test
    void rolesDoNotReachAcrossTenants() {
        SemanticModel all = model();
        Metric ours = all.metric("our_gmv").orElseThrow();
        SemanticSearch search = new SemanticSearch();
        assertThat(SemanticSearch.queryable(all, ours, OURS_ADMIN)).isTrue();
        assertThat(SemanticSearch.queryable(all, ours, THEIRS_ADMIN)).isFalse();
        assertThat(search.search(all, "我们的成交额", OURS_ADMIN)).isNotEmpty();
        assertThat(search.search(all, "我们的", THEIRS_ADMIN)).isEmpty();
        assertThat(search.mentions(all, "我们的成交额按我们的维度", THEIRS_ADMIN))
                .noneMatch(h -> h.key().startsWith("our_"));
    }

    @Test
    void whatIsComputedFromAHiddenObjectIsHiddenToo() {
        SemanticModel all = model();
        Metric gmv = base.metric("gmv").orElseThrow();
        // No owner of its own, as a metric made before owners were recorded.
        SemanticModel derived =
                all.toBuilder()
                        .putMetric(metric(gmv, "legacy", "旧指标", "gmv@v1", List.of("our_gmv")))
                        .build();
        assertThat(derived.forTenant("ours").metric("legacy")).isPresent();
        assertThat(derived.forTenant("theirs").metric("legacy")).isEmpty();
    }

    @Test
    void anotherTenantsDatasetLosesAHiddenDimensionButStaysValid() {
        SemanticModel all = model();
        Dataset ours = all.dataset("our_ds").orElseThrow();
        SemanticModel both =
                all.toBuilder().putDataset(ours).own(Owned.DATASET, "our_ds", "theirs").build();
        SemanticModel theirs = both.forTenant("theirs");
        assertThat(theirs.dataset("our_ds").orElseThrow().fieldForDimension("our_dim")).isEmpty();
        // The table was registered by the first tenant; the second one models on it as well.
        assertThat(theirs.table("warehouse", "our_table")).isPresent();
        new SemanticModelValidator().validate(theirs);
    }

    @Test
    void unknownOwnersAreClosedToEveryTenant() {
        SemanticModel orphaned =
                model().toBuilder().own(Owned.DATASET, "our_ds", SemanticModel.NOBODY).build();
        for (String tenant : List.of("ours", "theirs", "", "*")) {
            assertThat(orphaned.forTenant(tenant).dataset("our_ds")).as(tenant).isEmpty();
            assertThat(orphaned.forTenant(tenant).caliber("our_gmv@v1")).as(tenant).isEmpty();
        }
        assertThat(orphaned.forTenant("ours").metric("our_gmv")).isEmpty();
    }

    @Test
    void removingAnObjectForgetsItsOwner() {
        SemanticModel gone =
                model().toBuilder()
                        .removeMetric("our_gmv")
                        .removeDataset("our_ds")
                        .removeDimension("our_dim")
                        .removeTable("warehouse", "our_table")
                        .build();
        assertThat(gone.owners()).isEmpty();
    }

    @Test
    void onlyTheOwnerMayEditAndSharedObjectsNeedTheirEditor() {
        var open = new InMemorySemanticRepository(model());
        open.requireEditable(Owned.METRIC, "our_gmv", OURS_ADMIN);
        open.requireEditable(Owned.METRIC, "gmv", THEIRS_ADMIN);
        open.requireEditable(Owned.METRIC, "not_there", THEIRS_ADMIN);
        assertThatThrownBy(() -> open.requireEditable(Owned.METRIC, "our_gmv", THEIRS_ADMIN))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("不存在");
        SemanticRepository guarded =
                new SemanticRepository() {
                    @Override
                    public SemanticModel current() {
                        return open.current();
                    }

                    @Override
                    public SemanticModel update(UnaryOperator<SemanticModel.Builder> change) {
                        return open.update(change);
                    }

                    @Override
                    public boolean mayEditShared(String tenant) {
                        return tenant.equals("ours");
                    }
                };
        guarded.requireEditable(Owned.METRIC, "gmv", OURS_ADMIN);
        assertThatThrownBy(() -> guarded.requireEditable(Owned.METRIC, "gmv", THEIRS_ADMIN))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("平台指定的租户");
    }
}

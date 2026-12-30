package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.staffos.app.store.FieldValueProfileStore;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.FieldValueProfile;
import io.staffos.datasource.ValueCount;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ProfileBindingTest {
    private final SemanticModel base = DemoModel.load(LocalDate.of(2026, 12, 15));
    private final Scope admin = DemoModel.admin("admin");
    private final Scope reader = DemoModel.analyst("user", "华东");
    private final FieldValueProfileStore store = mock(FieldValueProfileStore.class);
    private final DataSourceService sources = mock(DataSourceService.class);
    private final SemanticRepository repo = mock(SemanticRepository.class);

    @Test
    void neverBorrowsNotesAcrossVisibleSourcesOrAfterRevocation() {
        // 演示库原大区来自关联表，此处将同一维度再绑定到一个可采集的主表字段。
        var old = base.dataset("ds_trade").orElseThrow();
        var fields =
                old.fields().stream()
                        .map(f ->
                                !"area".equals(f.dimension())
                                        ? f
                                        : new io.staffos.semantic.model.Dataset.DatasetField(
                                                f.key(),
                                                old.baseAlias() + ".area",
                                                f.dataType(),
                                                f.semanticType(),
                                                f.sensitivity(),
                                                f.dimension(),
                                                f.description()))
                        .toList();
        var ds =
                new io.staffos.semantic.model.Dataset(
                        old.key(),
                        old.name(),
                        old.domain(),
                        old.type(),
                        old.grain(),
                        old.dataSource(),
                        old.baseTable(),
                        old.baseAlias(),
                        old.joins(),
                        old.timeField(),
                        old.freshnessSla(),
                        fields,
                        null,
                        null,
                        List.of());
        var model = base.toBuilder().putDataset(ds).build();
        var source = mock(DataSourceRecord.class);
        when(source.key()).thenReturn(ds.dataSource());
        when(source.createdAt()).thenReturn(Instant.EPOCH);
        when(sources.get(admin.tenant(), ds.dataSource())).thenReturn(source);
        when(repo.current(admin)).thenReturn(model);
        when(repo.current(reader)).thenReturn(model);
        var col =
                ds.fieldForDimension("area")
                        .orElseThrow()
                        .expr()
                        .substring(ds.baseAlias().length() + 1);
        var profile =
                new FieldValueProfile(
                        admin.tenant(),
                        ds.dataSource(),
                        ds.baseTable(),
                        col,
                        "VARCHAR",
                        false,
                        20,
                        0,
                        2,
                        null,
                        null,
                        List.of(),
                        List.of(new ValueCount("UNKNOWN", 1)),
                        Instant.EPOCH);
        when(store.listByTable(
                        admin.tenant(),
                        ds.dataSource(),
                        ds.baseTable(),
                        ProfileBinding.of(source, ds)))
                .thenReturn(List.of(profile));
        var service =
                new OntologyEnrichmentService(
                        null,
                        sources,
                        repo,
                        store,
                        null,
                        null,
                        new PermissionEngine(),
                        Clock.systemUTC());
        var builder = model.toBuilder();
        for (var m : model.metrics()) {
            if (!model.datasetsOf(m.key()).equals(List.of(ds.key()))) {
                builder.removeMetric(m.key());
            }
        }
        var single = builder.build();
        assertThat(single.version()).isNotEqualTo(model.version());
        var keys = Set.of("area");
        assertThat(service.fallbackNotesForDimensions(single, admin, keys)).containsKey("area");
        assertThat(service.fallbackNotesForDimensions(model, admin, keys)).isEmpty();
        assertThat(service.fallbackNotesForDimensions(single, reader, keys)).isEmpty();
        when(source.version()).thenReturn(2L);
        assertThat(service.fallbackNotesForDimensions(single, admin, keys)).isEmpty();
    }
}

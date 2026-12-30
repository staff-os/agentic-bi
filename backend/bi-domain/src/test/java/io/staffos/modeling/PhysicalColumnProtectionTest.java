package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.DataSourceType;
import io.staffos.semantic.model.PhysicalTable;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class PhysicalColumnProtectionTest {
    @Test
    void omittedColumnsRetainPrivateEvidenceWithoutElevatingPublicAttributes() {
        try (var fx = new ModelingFixture()) {
            var jdbc = new JdbcTemplate(fx.h2);
            jdbc.execute(
                    "CREATE TABLE public_log(event_no INT PRIMARY KEY, dt DATE, place VARCHAR,"
                        + " contact_tel_text VARCHAR, notes VARCHAR, nickname VARCHAR, public_cost"
                        + " DECIMAL(15,2))");
            jdbc.execute("COMMENT ON COLUMN public_log.notes IS '联系电话'");
            fx.dataSources.sync("*", "warehouse");
            var meta =
                    fx.dataSources.tables("acme", "warehouse").stream()
                            .filter(table -> table.name().equals("public_log"))
                            .findFirst()
                            .orElseThrow();
            var record =
                    fx.service.create(
                            "acme",
                            "sam",
                            new ModelingService.CreateRequest(
                                    "protected_meta",
                                    "只保留日期",
                                    null,
                                    "trade",
                                    "warehouse",
                                    "public_log"));
            var original = record.draft();
            var draft =
                    original.withModel(
                            List.of(), List.of(original.field("dt").orElseThrow()), List.of());
            var before = fx.semantics.current(ModelingFixture.ADMIN);
            var after =
                    SpecCompiler.apply(
                                    before.toBuilder(),
                                    before,
                                    draft,
                                    null,
                                    DataSourceType.H2,
                                    List.of(meta),
                                    "acme",
                                    "sam",
                                    ModelingFixture.ANCHOR)
                            .build();
            var levels =
                    after.table("warehouse", "public_log").orElseThrow().columns().stream()
                            .collect(
                                    Collectors.toMap(
                                            PhysicalTable.Column::name,
                                            PhysicalTable.Column::sensitivity));
            assertThat(levels)
                    .containsEntry("contact_tel_text", 3)
                    .containsEntry("notes", 3)
                    .containsEntry("nickname", 2)
                    .containsEntry("place", 0)
                    .containsEntry("event_no", 0)
                    .containsEntry("dt", 0)
                    .containsEntry("public_cost", 0);
            assertThat(after.dataset(draft.key()).orElseThrow().fields()).hasSize(1);
            assertThat(PreviewMasks.of(after, "warehouse", DataSourceType.H2, meta, 1))
                    .containsExactlyInAnyOrder("contact_tel_text", "notes", "nickname");
        }
    }
}

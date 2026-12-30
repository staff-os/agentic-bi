package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PreviewMasksTest {
    private static final SemanticModel DEMO = DemoModel.load(ModelingFixture.ANCHOR);

    private static TableMeta.Column col(String name, String remarks) {
        return new TableMeta.Column(name, "varchar", true, false, remarks);
    }

    private static final TableMeta CUSTOMERS =
            new TableMeta(
                    "public",
                    "customers",
                    "TABLE",
                    null,
                    List.of(
                            col("id", null),
                            col("Mobile", null),
                            col("contact", "联系人手机"),
                            col("nickname", null),
                            col("pay_amount", null)));

    @Test
    void profilesAndPreviewsAgreeOnTokenBoundaries() {
        var table =
                new TableMeta(
                        "public",
                        "demo_fields",
                        "TABLE",
                        null,
                        List.of(
                                col("instrumentTelMasked", null),
                                col("contactTel", null),
                                col("address", null),
                                col("telemetry", null),
                                col("intelligence", null),
                                col("motelTel", null),
                                col("data", "联系电话")));
        assertThat(PreviewMasks.of(DEMO, "crm", DataSourceType.H2, table, 2))
                .containsExactlyInAnyOrder(
                        "instrumenttelmasked", "contacttel", "address", "moteltel", "data");
    }

    @Test
    void aTableNobodyModeledIsJudgedByNamesAndComments() {
        assertThat(PreviewMasks.of(DEMO, "crm", DataSourceType.MYSQL, CUSTOMERS, 2))
                .containsExactlyInAnyOrder("mobile", "contact");
        assertThat(PreviewMasks.of(DEMO, "crm", DataSourceType.MYSQL, CUSTOMERS, 0))
                .containsExactlyInAnyOrder("mobile", "contact", "nickname", "pay_amount");
        assertThat(PreviewMasks.of(DEMO, "crm", DataSourceType.MYSQL, CUSTOMERS, 3)).isEmpty();
    }

    @Test
    void aPublishedLevelDecidesAndUnusedColumnsAreStillJudged() {
        Dataset base = DEMO.dataset("ds_trade").orElseThrow();
        Dataset ds =
                new Dataset(
                        "ds_customers",
                        "客户",
                        base.domain(),
                        base.type(),
                        "",
                        "crm",
                        "customers",
                        "f",
                        List.of(),
                        "",
                        "",
                        List.of(
                                new Dataset.DatasetField(
                                        "contact",
                                        "f.contact",
                                        "varchar",
                                        base.fields().get(1).semanticType(),
                                        0,
                                        null,
                                        "联系人")),
                        null,
                        null,
                        List.of());
        SemanticModel model =
                DEMO.toBuilder()
                        .putDataset(ds)
                        .putTable(
                                new PhysicalTable(
                                        "crm",
                                        "customers",
                                        "",
                                        List.of(
                                                new PhysicalTable.Column(
                                                        "mobile", "varchar", 0, ""),
                                                new PhysicalTable.Column(
                                                        "contact", "varchar", 0, ""),
                                                new PhysicalTable.Column(
                                                        "nickname", "varchar", 3, "")),
                                        Map.of()))
                        .build();
        // contact was published as public; mobile was left out of the dataset; nickname was raised.
        assertThat(PreviewMasks.of(model, "crm", DataSourceType.MYSQL, CUSTOMERS, 2))
                .containsExactlyInAnyOrder("mobile", "nickname");
    }

    @Test
    void fileColumnsAreJudgedByTheirHeaders() {
        TableMeta file =
                new TableMeta(
                        "public",
                        "uploaded_data",
                        "TABLE",
                        null,
                        List.of(col("field_1", "手机号"), col("field_2", "城市")));
        assertThat(PreviewMasks.of(DEMO, "f1", DataSourceType.FILE, file, 2))
                .containsExactly("field_1");
    }
}

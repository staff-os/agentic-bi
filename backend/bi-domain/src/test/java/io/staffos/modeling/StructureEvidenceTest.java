package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.TableMeta;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

class StructureEvidenceTest {
    @ParameterizedTest
    @ValueSource(strings = {"INTERVAL", "POINT", "MULTIPOINT", "PRINT", "REALITY", "STRING"})
    void fragmentOfIntegerTypeIsNotNumeric(String raw) {
        assertThat(FieldInference.numeric(raw)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "TINYINT",
                "UNSIGNED BIGINT",
                "INT32",
                "UINT64",
                "FLOAT64",
                "NUMERIC(12,2)",
                "NUMBER",
                "DOUBLE PRECISION"
            })
    void knownDriverTypesKeepTheirRole(String raw) {
        assertThat(FieldInference.numeric(raw)).isTrue();
    }

    @Test
    void roleEvidenceIsBoundToWholeWords() {
        var num = new TableMeta.Column("prototype_fee", "DECIMAL(12,2)", false, false, "受理费（元）");
        var code = new TableMeta.Column("plantCode", "INT", false, false, "设备编码");
        assertThat(FieldInference.role(num, "prototype_fee", false))
                .isEqualTo(SemanticType.MEASURE);
        assertThat(FieldInference.role(code, "plantcode", false))
                .isEqualTo(SemanticType.IDENTIFIER);
        assertThat(ColumnEvidence.nonAdditive("registrationRate")).isTrue();
        assertThat(ColumnEvidence.nonAdditive("refund per visit")).isTrue();
        assertThat(ColumnEvidence.nonAdditive("tax_cumulative_amount")).isTrue();
        assertThat(ColumnEvidence.nonAdditive("separate_amount")).isFalse();
        assertThat(UnitEvidence.conflicts("parcels_weight", "公里")).isTrue();
        assertThat(UnitEvidence.conflicts("cargoWeight", "吨")).isFalse();
    }

    @Test
    void measureRoleAndEligibleForeignKeySurviveUnrelatedNameFragments() {
        try (var fixture = new ModelingFixture()) {
            var db = new JdbcTemplate(fixture.h2);
            db.execute(
                    "CREATE TABLE evidence_base(site_id INT PRIMARY KEY, satellite VARCHAR,"
                            + " restricted_tel_alt VARCHAR, notes VARCHAR)");
            db.execute("COMMENT ON TABLE evidence_base IS '场馆资料'");
            db.execute("COMMENT ON COLUMN evidence_base.satellite IS '卫星组别'");
            db.execute("COMMENT ON COLUMN evidence_base.notes IS '应急联系电话'");
            db.execute("INSERT INTO evidence_base VALUES(1,'北侧','secret','private')");
            db.execute(
                    "CREATE TABLE dim_evidence(event_id INT PRIMARY KEY, entry_day DATE, site_id"
                            + " INT REFERENCES evidence_base(site_id), prototype_fee DECIMAL(12,2),"
                            + " cumulative_amount DECIMAL(12,2), rate_per_item DECIMAL(12,2))");
            db.execute("COMMENT ON COLUMN dim_evidence.prototype_fee IS '检测费（元）'");
            db.execute("COMMENT ON COLUMN dim_evidence.cumulative_amount IS '出账金额（元）'");
            db.execute("COMMENT ON COLUMN dim_evidence.rate_per_item IS '借用金额（元）'");
            db.execute("INSERT INTO dim_evidence VALUES(1,CURRENT_DATE,1,20,30,40)");
            fixture.dataSources.sync("*", "warehouse");
            var tables =
                    fixture.dataSources.tables("acme", "warehouse").stream()
                            .filter(x -> x.name().contains("evidence"))
                            .toList();
            var planner =
                    new DatabasePlanner(fixture.service, fixture.dataSources, fixture.semantics);
            var candidate =
                    planner
                            .analyze(
                                    ModelingFixture.SAM,
                                    "warehouse",
                                    "trade",
                                    tables,
                                    true,
                                    List.of(),
                                    n -> {})
                            .stream()
                            .filter(p -> p.table().endsWith("dim_evidence"))
                            .findFirst()
                            .orElseThrow();
            assertThat(candidate.status()).as("%s", candidate).isEqualTo("READY");
            assertThat(candidate.role()).isEqualTo("FACT");
            assertThat(candidate.metrics().toString())
                    .contains("SUM(prototype_fee)")
                    .doesNotContain("cumulative_amount", "rate_per_item");
            assertThat(candidate.dimensions()).contains("卫星组别");
            assertThat(candidate.toString())
                    .doesNotContain("restricted_tel_alt", "应急联系电话", "private");
        }
    }
}

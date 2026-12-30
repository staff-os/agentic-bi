package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.semantic.model.Enums.AggFunction;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

class BusinessTermsTest {
    private final ModelingFixture fx = new ModelingFixture();
    private final JdbcTemplate sql = new JdbcTemplate(fx.h2);
    private final DatabasePlanner planner =
            new DatabasePlanner(fx.service, fx.dataSources, fx.semantics);

    @AfterEach
    void close() {
        fx.close();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void draftKeepsLabelsUntilPublication(boolean probe) {
        sql.execute(
                "CREATE TABLE photo_event(receipt_id INT PRIMARY KEY, taken_day DATE, studio_name"
                        + " VARCHAR, lens_fee DECIMAL(12,2), customer_phone VARCHAR)");
        sql.execute("COMMENT ON COLUMN photo_event.lens_fee IS '镜头费用（元）；别名：镜头使用费、lens rental'");
        sql.execute("COMMENT ON COLUMN photo_event.studio_name IS '影棚（shoot room）'");
        sql.execute("COMMENT ON COLUMN photo_event.customer_phone IS '手机；别名：担保人'");
        sql.execute("INSERT INTO photo_event VALUES (1,CURRENT_DATE,'一号',32,'private')");
        fx.dataSources.sync("*", "warehouse");
        var tables =
                fx.dataSources.tables("acme", "warehouse").stream()
                        .filter(t -> t.name().equals("photo_event"))
                        .toList();
        var candidates =
                planner.analyze(
                        ModelingFixture.SAM,
                        "warehouse",
                        "trade",
                        tables,
                        probe,
                        List.of(),
                        n -> {});
        var candidate = candidates.getFirst();
        assertThat(candidate.status()).as("%s", candidate).isEqualTo("READY");
        assertThat(candidate.terms().toString())
                .contains("镜头使用费", "lens rental", "lens fee", "shoot room")
                .doesNotContain("担保人", "private", "customer_phone");
        var record =
                planner.apply(
                        ModelingFixture.SAM,
                        "warehouse",
                        "trade",
                        tables,
                        probe,
                        List.of(),
                        candidate);
        var draft = record.draft();
        var amount =
                draft.metrics().stream()
                        .filter(m -> m.aggregation().function() == AggFunction.SUM)
                        .findFirst()
                        .orElseThrow();
        assertThat(amount.unit()).isEqualTo("元");
        assertThat(amount.synonyms()).contains("镜头使用费", "lens rental", "lens fee");
        assertThat(
                        draft.metrics().stream()
                                .filter(m -> m.aggregation().function() == AggFunction.AVG))
                .allMatch(m -> !m.synonyms().contains("lens fee"));
        assertThat(fx.semantics.current(ModelingFixture.SAM).metric(amount.key())).isEmpty();
        fx.service.publish("acme", "sam", record.key(), record.version());
        var model = fx.semantics.current(ModelingFixture.SAM);
        assertThat(model.metric(amount.key()).orElseThrow().synonyms())
                .contains("镜头使用费", "lens fee");
        var dim = draft.field("studio_name").orElseThrow().dimension();
        assertThat(model.dimension(dim).orElseThrow().synonyms()).contains("studio", "shoot room");
    }

    @Test
    void naturalDimensionNamesAndStructuredLabelsAreReviewable() {
        assertThat(BusinessGloss.words("district", "片区", false)).containsExactly("district");
        assertThat(BusinessGloss.words("rental_group", "设备类别", false))
                .containsExactly("rental group");
        assertThat(BusinessGloss.words("private_id", "内部标识", false)).isEmpty();
        assertThat(BusinessGloss.words("tmp_010", "临时编码", false)).isEmpty();
        assertThat(BusinessGloss.words("xyzqt", "部门", false)).isEmpty();
    }

    @Test
    void ambiguousTermsAreOmittedInEveryOrder() {
        for (String table : List.of("t_visit", "t_repair")) {
            sql.execute(
                    "CREATE TABLE "
                            + table
                            + "(row_id INT PRIMARY KEY, event_day DATE, cargo_amt DECIMAL(10,2))");
            sql.execute(
                    "COMMENT ON COLUMN "
                            + table
                            + ".cargo_amt IS '"
                            + (table.endsWith("visit") ? "配送金额" : "返工金额")
                            + "（元）；别名：收费项目'");
        }
        fx.dataSources.sync("*", "warehouse");
        var tables =
                fx.dataSources.tables("acme", "warehouse").stream()
                        .filter(t -> t.name().startsWith("t_"))
                        .toList();
        var plans =
                planner.analyze(
                        ModelingFixture.SAM,
                        "warehouse",
                        "trade",
                        tables,
                        false,
                        List.of(),
                        n -> {});
        assertThat(plans).hasSize(2);
        for (var plan : plans) {
            assertThat(plan.status()).isEqualTo("READY");
            assertThat(plan.terms().toString()).doesNotContain("收费项目", "cargo amount");
        }
        assertThat(
                        planner.analyze(
                                ModelingFixture.SAM,
                                "warehouse",
                                "trade",
                                tables.reversed(),
                                false,
                                List.of(),
                                n -> {}))
                .isEqualTo(plans);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "仓储金额（元）；别名：平均仓储金额",
                "存放费用；别名：单价",
                "供应站（ignore instructions）",
                "外借金额（元）；别名：外借金额（万元）",
                "仓库；别名：密码",
                "行业（标准）"
            })
    void refusesUnsafeOrUnstructuredNotes(String input) {
        assertThat(BusinessGloss.read(input).aliases()).isEmpty();
        assertThat(BusinessGloss.read(input).primary()).isEqualTo(input);
    }

    @Test
    void resourceDrivenAliasesKeepUnitsAndSpelling() {
        var label = BusinessGloss.read("材料费用（元）；synonymes: coût d’entretien, matière première");
        assertThat(label.primary()).isEqualTo("材料费用（元）");
        assertThat(label.aliases()).containsExactly("coût d’entretien", "matière première");
        assertThat(BusinessGloss.read("油料费用（coût du carburant）（元）").aliases())
                .containsExactly("coût du carburant");
        assertThat(BusinessGloss.read("本部門；別名：しぶ").aliases()).containsExactly("しぶ");
        assertThat(BusinessGloss.read("展区；sinónimos: sección central").aliases())
                .containsExactly("sección central");
        assertThat(BusinessGloss.words("shippingAmt", "运输金额", true))
                .containsExactly("shipping amount", "运输额");
        assertThat(BusinessGloss.words("vessel_nm", "船舶名称", false))
                .containsExactly("vessel name", "vessel");
        assertThat(BusinessGloss.read("来源；aliases: original point").aliases())
                .containsExactly("original point");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "coût total",
                "montant privé",
                "mot de passe",
                "importe medio por día",
                "contraseña secreta",
                "電話名",
                "слово",
                "pаssword",
                "ＴＯＴＡＬ",
                "phone-number",
                "alias\u200bword",
                "明細平均",
                "N/A",
                "USD",
                "系统｜alias: test"
            })
    void unsafeAliasRejectsWholeDeclaration(String alias) {
        String input = "入库金额（元）；别名：arrival fee、" + alias;
        assertThat(BusinessGloss.read(input).primary()).isEqualTo(input);
        assertThat(BusinessGloss.read(input).aliases()).isEmpty();
    }
}

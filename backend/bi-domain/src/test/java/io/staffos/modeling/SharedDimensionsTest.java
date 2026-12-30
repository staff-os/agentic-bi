package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Enums.AggFunction;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class SharedDimensionsTest {
    private static final String SOURCE = "warehouse";
    private final ModelingFixture fx = new ModelingFixture();
    private final JdbcTemplate sql = new JdbcTemplate(fx.h2);

    @AfterEach
    void close() {
        fx.close();
    }

    private void setup() {
        sql.execute("CREATE TABLE sd_site(site_id INT PRIMARY KEY,sector VARCHAR(20))");
        sql.execute("COMMENT ON COLUMN sd_site.sector IS '经营片区'");
        sql.execute("INSERT INTO sd_site VALUES(1,'甲区'),(2,'乙区')");
        create("sd_z", "site_id", "入账金额", "排期类别：A-预约 B-即时");
        create("sd_a", "site_id", "扣回金额", "排期类别：A-预约 B-即时");
        create("sd_other", "other_id", "退款金额", "排期类别：A-即时 B-预约");
        sql.execute("COMMENT ON COLUMN sd_other.other_id IS '退回场地编号'");
        sql.execute(
                "INSERT INTO sd_z VALUES"
                    + " (1,1,'一店','A','完成','2026-03-05',70),(2,1,'一店','A','完成','2026-03-05',30),(3,2,'二店','B','完成','2026-03-05',30)");
        sql.execute(
                "INSERT INTO sd_a VALUES"
                    + " (1,1,'一店','A','完成','2026-03-05',3),(2,1,'一店','A','完成','2026-03-05',4),(3,2,'二店','B','完成','2026-03-05',5)");
        sql.execute("INSERT INTO sd_other VALUES (1,1,'一店','B','完成','2026-03-05',10)");
        fx.dataSources.sync("*", SOURCE);
    }

    private void create(String table, String key, String amount, String labels) {
        sql.execute(
                "CREATE TABLE "
                        + table
                        + "(event_id INT PRIMARY KEY,"
                        + key
                        + " INT,site_name VARCHAR(20),slot VARCHAR(3),phase VARCHAR(20),dt"
                        + " DATE,amount DECIMAL(16,2),FOREIGN KEY("
                        + key
                        + ") REFERENCES sd_site(site_id))");
        sql.execute("COMMENT ON COLUMN " + table + "." + key + " IS '场地编号'");
        sql.execute("COMMENT ON COLUMN " + table + ".site_name IS '场地名称'");
        sql.execute("COMMENT ON COLUMN " + table + ".phase IS '办理状态'");
        sql.execute("COMMENT ON COLUMN " + table + ".slot IS '" + labels + "'");
        sql.execute("COMMENT ON COLUMN " + table + ".amount IS '" + amount + "（元）'");
    }

    private DatasetSpec publish(DatasetRecord row) {
        return fx.service.publish("acme", "sam", row.key(), row.version()).record().published();
    }

    private static String dimension(DatasetSpec spec, String field) {
        return spec.field(field).orElseThrow().dimension();
    }

    @Test
    void explicitCompositeReferenceOverridesAmbiguousStorageNameOnlyWithVerifiedKeys() {
        sql.execute(
                "CREATE TABLE art_map(tenant_no INT, room_no CHAR(2), zone VARCHAR(16),PRIMARY"
                        + " KEY(tenant_no,room_no))");
        sql.execute("COMMENT ON TABLE art_map IS '展厅资料'");
        sql.execute("COMMENT ON COLUMN art_map.zone IS '楼区'");
        sql.execute("INSERT INTO art_map VALUES (1,'11','东翼'),(2,'11','西翼')");
        sql.execute("CREATE TABLE art_link(one_id INT, two_id INT,PRIMARY KEY(one_id,two_id))");
        sql.execute("COMMENT ON TABLE art_link IS '展厅关系表'");
        for (String name : List.of("art_entry", "art_loan", "art_unknown")) {
            String field = name.equals("art_loan") ? "venue" : "hall";
            String constraint =
                    name.equals("art_unknown")
                            ? ""
                            : ", FOREIGN KEY(tenant_no,"
                                    + field
                                    + ") REFERENCES art_map(tenant_no,room_no)";
            sql.execute(
                    "CREATE TABLE "
                            + name
                            + "(event_no INT PRIMARY KEY, tenant_no INT,"
                            + field
                            + " CHAR(2), dt DATE, ticket_fee DECIMAL(10,2)"
                            + constraint
                            + ")");
            sql.execute(
                    "COMMENT ON COLUMN "
                            + name
                            + ".ticket_fee IS '"
                            + (name.equals("art_loan") ? "借用费" : "入场费")
                            + "（元）'");
            sql.execute("COMMENT ON COLUMN " + name + "." + field + " IS '展厅编号'");
            sql.execute(
                    "INSERT INTO "
                            + name
                            + " VALUES (1,1,'11',CURRENT_DATE,10),(2,2,'11',CURRENT_DATE,30)");
        }
        fx.dataSources.sync("*", SOURCE);
        var tables =
                fx.dataSources.tables("acme", SOURCE).stream()
                        .filter(t -> t.name().startsWith("art_"))
                        .toList();
        var planner = new DatabasePlanner(fx.service, fx.dataSources, fx.semantics);
        var plans =
                planner.analyze(
                        ModelingFixture.SAM, SOURCE, "trade", tables, true, List.of(), n -> {});
        assertThat(plans)
                .anyMatch(p -> p.table().endsWith("art_link") && p.status().equals("BLOCKED"));
        var records = new ArrayList<DatasetRecord>();
        for (var c : plans) {
            if (c.status().equals("READY")) {
                var draft =
                        planner.apply(
                                ModelingFixture.SAM, SOURCE, "trade", tables, true, List.of(), c);
                if (c.table().endsWith("art_unknown")) {
                    assertThat(draft.draft().joins()).isEmpty();
                } else {
                    assertThat(draft.draft().joins())
                            .singleElement()
                            .satisfies(j -> assertThat(j.keys()).hasSize(2));
                    records.add(draft);
                }
            }
        }
        assertThat(records).hasSize(2);
        var a = publish(records.getFirst());
        var b = publish(records.getLast());
        String key = dimension(a, "zone");
        assertThat(dimension(b, "zone")).isEqualTo(key);
        assertThat(a.dimension(key).orElseThrow().synonyms()).contains("zone");
    }

    @Test
    void simultaneousDraftsAlignOnlyAfterPublicationAndReplayInDependencyOrder() {
        setup();
        var planner = new DatabasePlanner(fx.service, fx.dataSources, fx.semantics);
        var tables =
                fx.dataSources.tables("acme", SOURCE).stream()
                        .filter(t -> t.name().startsWith("sd_"))
                        .toList();
        var batch =
                planner.analyze(
                        ModelingFixture.SAM, SOURCE, "trade", tables, true, List.of(), n -> {});
        List<DatasetRecord> generated = new ArrayList<>();
        for (var name : List.of("sd_z", "sd_a", "sd_other")) {
            var selected =
                    batch.stream().filter(c -> c.table().endsWith(name)).findFirst().orElseThrow();
            generated.add(
                    planner.apply(
                            ModelingFixture.SAM,
                            SOURCE,
                            "trade",
                            tables,
                            true,
                            List.of(),
                            selected));
        }
        var one = publish(generated.getFirst());
        var candidate = generated.get(1);
        assertThat(dimension(candidate.draft(), "sector")).isNotEqualTo(dimension(one, "sector"));
        var validation = fx.service.validate("acme", candidate.key(), null);
        assertThat(validation.issues())
                .anyMatch(i -> !i.blocking() && i.message().contains("同一维表"));
        var preview =
                fx.service.impactCandidate(
                        ModelingFixture.SAM,
                        fx.semantics.current(ModelingFixture.SAM),
                        candidate.key(),
                        candidate.version());
        assertThat(
                        preview.dataset(candidate.key())
                                .orElseThrow()
                                .fieldForDimension(dimension(one, "sector")))
                .isPresent();
        assertThat(fx.semantics.current(ModelingFixture.SAM).dataset(candidate.key())).isEmpty();
        var two = publish(candidate);
        var other = publish(generated.get(2));
        for (String key : List.of("sector", "site_name", "slot")) {
            String shared = dimension(one, key);
            assertThat(dimension(two, key)).isEqualTo(shared);
            assertThat(two.dimension(shared)).isEmpty();
            assertThat(dimension(other, key)).isNotEqualTo(shared);
        }
        assertThat(dimension(two, "phase")).isNotEqualTo(dimension(one, "phase"));
        checkTotals(one, two);
        fx.restart();
        fx.service.loadPublished();
        checkTotals(one, two);
        var changed = one.mapDimension(dimension(one, "slot"), d -> d.withValues(List.of()));
        assertThat(fx.service.validate("acme", one.key(), changed).publishable()).isFalse();
        assertThatThrownBy(() -> fx.service.delete("acme", one.key()))
                .isInstanceOf(BiException.class);
    }

    private static String amount(DatasetSpec d) {
        return d.metrics().stream()
                .filter(m -> m.aggregation().function() == AggFunction.SUM && m.unit().equals("元"))
                .findFirst()
                .orElseThrow()
                .key();
    }

    private void checkTotals(DatasetSpec a, DatasetSpec b) {
        String x = amount(a);
        String y = amount(b);
        String group = dimension(a, "sector");
        var range =
                TimeSpec.TimeRange.absolute(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31));
        var q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of(x), SemanticQuery.MetricRef.of(y)),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of(group)),
                        null,
                        null,
                        new TimeSpec(null, null, range, List.of(), null, null),
                        List.of(),
                        20,
                        null);
        var result = fx.queries.execute(q, ModelingFixture.ADMIN);
        assertThat(result.rows())
                .containsExactlyInAnyOrder(
                        Map.of(group, "甲区", x, 100.0, y, 7.0),
                        Map.of(group, "乙区", x, 30.0, y, 5.0));
        assertThat(result.sql()).contains("UNION ALL").doesNotContain("JOIN sd_z", "JOIN sd_a");
    }

    private DatasetRecord single(String name, String domain) {
        var draft =
                fx.service.create(
                        "acme",
                        "sam",
                        new ModelingService.CreateRequest(
                                "single_" + name, name, null, domain, SOURCE, name));
        var auto = fx.service.automatic(ModelingFixture.ADMIN, draft.key(), draft.draft(), 0);
        var plan = auto.preview(ModelingFixture.ADMIN, 0);
        var choices = new ArrayList<>(List.of("grain"));
        plan.metrics().forEach(m -> choices.add("metric:" + m.key()));
        var next =
                auto.apply(
                        ModelingFixture.ADMIN,
                        new AutoModeler.Adoption(0, draft.draft(), plan.signature(), choices));
        return fx.service.save("acme", "sam", draft.key(), next, 0);
    }

    @Test
    void distinctPhysicalKeysNeedTheSameDeclaredRoleAndASingleVerifiedReference() {
        setup();
        for (String key : List.of("venue_id", "place_id", "from_site_id")) {
            String table = "sd_" + key;
            create(table, key, "收取费用", "排期类别：A-预约 B-即时");
            sql.execute("INSERT INTO " + table + " VALUES (1,1,'一店','A','完成','2026-03-05',8)");
        }
        sql.execute("COMMENT ON COLUMN sd_place_id.place_id IS NULL");
        fx.dataSources.sync("*", SOURCE);
        var planner = new DatabasePlanner(fx.service, fx.dataSources, fx.semantics);
        var tables =
                fx.dataSources.tables("acme", SOURCE).stream()
                        .filter(t -> t.name().startsWith("sd_"))
                        .toList();
        var batch =
                planner.analyze(
                        ModelingFixture.SAM, SOURCE, "trade", tables, true, List.of(), n -> {});
        var records = new ArrayList<DatasetRecord>();
        for (String table : List.of("sd_z", "sd_venue_id", "sd_place_id", "sd_from_site_id")) {
            var selected =
                    batch.stream().filter(c -> c.table().endsWith(table)).findFirst().orElseThrow();
            records.add(
                    planner.apply(
                            ModelingFixture.SAM,
                            SOURCE,
                            "trade",
                            tables,
                            true,
                            List.of(),
                            selected));
        }
        var original = publish(records.get(0));
        assertThat(original.joins().getFirst().evidence()).startsWith("fk:");
        String expected = dimension(original, "sector");
        assertThat(dimension(publish(records.get(1)), "sector")).isEqualTo(expected);
        assertThat(dimension(publish(records.get(2)), "sector")).isNotEqualTo(expected);
        assertThat(dimension(publish(records.get(3)), "sector")).isNotEqualTo(expected);
    }

    @Test
    void restrictedCompanionCannotEstablishCommonIdentity() {
        setup();
        var first = publish(single("sd_z", "trade"));
        var next = single("sd_a", "trade");
        var f = next.draft().field("site_id").orElseThrow();
        var restricted =
                new DatasetSpec.FieldSpec(
                        f.key(),
                        f.alias(),
                        f.column(),
                        f.dataType(),
                        f.role(),
                        f.name(),
                        f.description(),
                        2,
                        true,
                        f.dimension(),
                        false,
                        null);
        var saved =
                fx.service.save(
                        "acme",
                        "sam",
                        next.key(),
                        next.draft().withField(restricted),
                        next.version());
        var second = publish(saved);
        assertThat(dimension(first, "site_name")).isNotEqualTo(dimension(second, "site_name"));
    }

    @Test
    void differentDomainsRemainIndependent() {
        setup();
        var first = publish(single("sd_z", "trade"));
        var other = publish(single("sd_a", "supply"));
        for (String field : List.of("site_name", "slot")) {
            assertThat(dimension(first, field)).isNotEqualTo(dimension(other, field));
        }
    }

    @Test
    void customDimensionsAreNotReplacedByThePreviousOwner() {
        setup();
        var first = publish(single("sd_z", "trade"));
        var next = single("sd_a", "trade");
        var key = dimension(next.draft(), "site_name");
        var edited =
                next.draft()
                        .mapDimension(
                                key,
                                d ->
                                        new DatasetSpec.DimensionSpec(
                                                d.key(),
                                                "手工展示名称",
                                                d.synonyms(),
                                                d.type(),
                                                d.parent(),
                                                d.values()));
        var saved = fx.service.save("acme", "sam", next.key(), edited, next.version());
        var second = publish(saved);
        assertThat(dimension(first, "site_name")).isNotEqualTo(dimension(second, "site_name"));
        assertThat(second.dimension(key).orElseThrow().name()).isEqualTo("手工展示名称");
    }

    @Test
    void directModelingDoesNotTreatSimilarFieldNamesOrReversedCodesAsShared() {
        setup();
        var first = publish(single("sd_z", "trade"));
        var second = publish(single("sd_a", "trade"));
        assertThat(dimension(first, "site_name")).isEqualTo(dimension(second, "site_name"));
        assertThat(dimension(first, "phase")).isNotEqualTo(dimension(second, "phase"));
        var reversed = publish(single("sd_other", "trade"));
        assertThat(dimension(first, "slot")).isNotEqualTo(dimension(reversed, "slot"));
    }
}

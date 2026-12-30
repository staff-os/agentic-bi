package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Hashing;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.KeyMetadata;
import io.staffos.modeling.DatasetSpec.KeyPair;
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

class EntityEvidenceTest {
    private static final String SOURCE = "warehouse";
    private final ModelingFixture fx = new ModelingFixture();
    private final JdbcTemplate sql = new JdbcTemplate(fx.h2);
    private final DatabasePlanner planner =
            new DatabasePlanner(fx.service, fx.dataSources, fx.semantics);

    @AfterEach
    void close() {
        fx.close();
    }

    private void facts() {
        sql.execute(
                "CREATE TABLE ev_registry(district_no INT, stand_no INT, wing VARCHAR(40),PRIMARY"
                        + " KEY(stand_no,district_no), UNIQUE(district_no,stand_no))");
        sql.execute("COMMENT ON TABLE ev_registry IS '陈列设施资料'");
        sql.execute("COMMENT ON COLUMN ev_registry.wing IS '展馆分区'");
        sql.execute("INSERT INTO ev_registry VALUES (1,8,'北区'),(2,8,'南区')");
        sql.execute(
                "CREATE TABLE ev_make(id INT PRIMARY KEY, dt DATE, district_id INT, stand_id INT,"
                    + " cost DECIMAL(12,2), state_code VARCHAR(12), FOREIGN"
                    + " KEY(stand_id,district_id) REFERENCES ev_registry(stand_no,district_no))");
        sql.execute(
                "CREATE TABLE ev_fix(id INT PRIMARY KEY, dt DATE, district_key INT, stand_code INT,"
                        + " fee DECIMAL(12,2), state_key VARCHAR(12), FOREIGN"
                        + " KEY(district_key,stand_code) REFERENCES"
                        + " ev_registry(district_no,stand_no))");
        sql.execute("COMMENT ON COLUMN ev_make.state_code IS '登记状态：S-正常 P-暂停'");
        sql.execute("COMMENT ON COLUMN ev_fix.state_key IS '登记状态：P-暂停 S-正常'");
        sql.execute("COMMENT ON COLUMN ev_make.cost IS '搭建成本（元）'");
        sql.execute("COMMENT ON COLUMN ev_fix.fee IS '维护费用（元）'");
        sql.execute(
                "INSERT INTO ev_make"
                    + " VALUES(11,'2026-05-01',1,8,7,'P'),(12,'2026-05-02',1,8,9,'S'),(13,'2026-05-01',2,8,10,'P')");
        sql.execute(
                "INSERT INTO ev_fix"
                        + " VALUES(11,'2026-05-01',1,8,40,'P'),(12,'2026-05-03',2,8,0,'S')");
    }

    private List<TableMeta> tables() {
        fx.dataSources.sync("*", SOURCE);
        return fx.dataSources.tables("acme", SOURCE).stream()
                .filter(t -> t.name().startsWith("ev_"))
                .toList();
    }

    private List<DatasetRecord> drafts(List<TableMeta> tables, String... names) {
        var analysis =
                planner.analyze(
                        ModelingFixture.SAM, SOURCE, "trade", tables, true, List.of(), n -> {});
        var records = new ArrayList<DatasetRecord>();
        for (String name : names) {
            var chosen =
                    analysis.stream()
                            .filter(c -> c.table().endsWith(name))
                            .findFirst()
                            .orElseThrow();
            assertThat(chosen.status()).as("%s", chosen).isEqualTo("READY");
            records.add(
                    planner.apply(
                            ModelingFixture.SAM, SOURCE, "trade", tables, true, List.of(), chosen));
        }
        return records;
    }

    private DatasetSpec publish(DatasetRecord row) {
        return fx.service.publish("acme", "sam", row.key(), row.version()).record().published();
    }

    private static String group(DatasetSpec spec, String column) {
        return spec.field(column).orElseThrow().dimension();
    }

    private static String total(DatasetSpec spec) {
        return spec.metrics().stream()
                .filter(m -> m.aggregation().function() == AggFunction.SUM)
                .findFirst()
                .orElseThrow()
                .key();
    }

    @Test
    void identicalCompanionLabelsCannotOverrideDistinctForeignTargets() {
        for (String kind : List.of("dock", "studio")) {
            String ref = "ev_" + kind;
            String fact = ref + "_log";
            sql.execute("CREATE TABLE " + ref + "(site_id INT PRIMARY KEY, sector VARCHAR(20))");
            sql.execute("COMMENT ON COLUMN " + ref + ".sector IS '所属片区'");
            sql.execute("INSERT INTO " + ref + " VALUES(1,'中心区')");
            sql.execute(
                    "CREATE TABLE "
                            + fact
                            + "(event_id INT PRIMARY KEY, dt DATE, site_id INT, site_name"
                            + " VARCHAR(20), amount DECIMAL(12,2), FOREIGN KEY(site_id) REFERENCES "
                            + ref
                            + "(site_id))");
            sql.execute("COMMENT ON COLUMN " + fact + ".site_id IS '场地编号'");
            sql.execute("COMMENT ON COLUMN " + fact + ".site_name IS '场地名称'");
            sql.execute("COMMENT ON COLUMN " + fact + ".amount IS '维护费用（元）'");
            sql.execute("INSERT INTO " + fact + " VALUES(1,'2026-05-01',1,'一号场',12)");
        }
        var batch = drafts(tables(), "ev_dock_log", "ev_studio_log");
        var dock = publish(batch.getFirst());
        var studio = publish(batch.getLast());
        assertThat(dock.joins()).extracting(DatasetSpec.JoinSpec::table).containsExactly("ev_dock");
        assertThat(studio.joins())
                .extracting(DatasetSpec.JoinSpec::table)
                .containsExactly("ev_studio");
        assertThat(group(dock, "sector")).isNotNull().isNotEqualTo(group(studio, "sector"));
        assertThat(group(dock, "site_name")).isNotNull().isNotEqualTo(group(studio, "site_name"));
    }

    @Test
    void orderedForeignPairsAndReversedDictionaryDeclarationsRetainRealMeaning() {
        facts();
        var batch = drafts(tables(), "ev_make", "ev_fix");
        var first = publish(batch.getFirst());
        var row = batch.getLast();
        var changed =
                row.draft()
                        .mapDimension(
                                group(row.draft(), "wing"),
                                d ->
                                        new DatasetSpec.DimensionSpec(
                                                d.key(),
                                                d.name(),
                                                List.of("同一属性的候选说法"),
                                                d.type(),
                                                d.parent(),
                                                d.values()));
        var other = publish(fx.service.save("acme", "sam", row.key(), changed, row.version()));
        String dim = group(first, "wing");
        assertThat(group(other, "wing")).isEqualTo(dim);
        assertThat(group(other, "state_key")).isEqualTo(group(first, "state_code"));
        assertThat(
                        fx.semantics
                                .current(ModelingFixture.SAM)
                                .dimension(dim)
                                .orElseThrow()
                                .synonyms())
                .doesNotContain("同一属性的候选说法");
        fx.restart();
        fx.service.loadPublished();
        var left = total(first);
        var right = total(other);
        var range =
                TimeSpec.TimeRange.absolute(LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31));
        var query =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(
                                SemanticQuery.MetricRef.of(left),
                                SemanticQuery.MetricRef.of(right)),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of(dim)),
                        null,
                        null,
                        new TimeSpec(null, null, range, List.of(), null, null),
                        List.of(),
                        10,
                        null);
        var answer = fx.queries.execute(query, ModelingFixture.ADMIN);
        assertThat(answer.rows())
                .containsExactlyInAnyOrder(
                        Map.of(dim, "北区", left, 16.0, right, 40.0),
                        Map.of(dim, "南区", left, 10.0, right, 0.0));
    }

    @Test
    void integrityRejectsMissingKeysSwappedPairsAndChangedColumnEvenBeforeExecution() {
        facts();
        var available = tables();
        var draft = drafts(available, "ev_make").getFirst().draft();
        var source = fx.dataSources.get("acme", SOURCE);
        var base =
                available.stream()
                        .filter(t -> t.name().equals("ev_make"))
                        .findFirst()
                        .orElseThrow();
        var target =
                available.stream()
                        .filter(t -> t.name().equals("ev_registry"))
                        .findFirst()
                        .orElseThrow();
        var join = draft.joins().getFirst();
        var keys = join.keys();
        assertThat(RelationStamp.current(join.evidence(), source, base, target, keys)).isTrue();
        assertThat(RelationStamp.current(join.evidence(), source, base, target, keys.reversed()))
                .isFalse();
        assertThat(
                        RelationStamp.current(
                                join.evidence(), source, base, target, List.of(keys.getFirst())))
                .isFalse();
        assertThat(
                        RelationStamp.current(
                                join.evidence(),
                                source,
                                base,
                                target,
                                List.of(
                                        new KeyPair("stand_id", "district_no"),
                                        new KeyPair("district_id", "stand_no"))))
                .isFalse();
        var changed =
                new TableMeta(
                        target.schema(), target.name(), target.type(), "变更了业务说明", target.columns());
        assertThat(RelationStamp.current(join.evidence(), source, base, changed, keys)).isFalse();
        assertThat(RelationStamp.complete(target, List.of("district_no", "district_no"))).isFalse();
        assertThat(RelationStamp.complete(target, List.of("district_no"))).isFalse();
        assertThat(RelationStamp.complete(base, List.of())).isFalse();
        var incomplete =
                GrainEvidence.capture(source, base, draft, List.of("district_id"), "明细事实表");
        assertThat(incomplete.coversIdentity(source, base, draft)).isFalse();
        var from = fx.dataSources.keys("acme", SOURCE, base);
        var to = fx.dataSources.keys("acme", SOURCE, target);
        String structural = RelationStamp.issue(source, base, from, target, to, keys, false);
        assertThat(RelationStamp.current(structural, source, base, target, keys)).isTrue();
        assertThat(RelationStamp.matches(structural, source, base, from, target, to, keys, false))
                .isTrue();
        assertThat(RelationStamp.matches(structural, source, base, from, target, to, keys, true))
                .isFalse();
        assertThat(RelationStamp.current(structural, source, base, target, keys.reversed()))
                .isFalse();
        var legacy =
                "fk:"
                        + Hashing.sha256(
                                List.of(
                                                source.key(),
                                                source.version(),
                                                base,
                                                from,
                                                target,
                                                to,
                                                keys)
                                        .toString());
        assertThat(RelationStamp.matches(legacy, source, base, from, target, to, keys, true))
                .isTrue();
        assertThat(RelationStamp.current(legacy, source, base, target, keys)).isFalse();
        var shifted = new KeyMetadata(true, to.primary().reversed(), to.foreign());
        assertThat(RelationStamp.matches(legacy, source, base, from, target, shifted, keys, true))
                .isFalse();
        assertThat(
                        RelationStamp.matches(
                                join.evidence(), source, base, from, target, shifted, keys, true))
                .isFalse();
    }

    @Test
    void publishingMustNotRetainSharedReferencesAfterLiveKeyLoss() {
        facts();
        var batch = drafts(tables(), "ev_make", "ev_fix");
        publish(batch.getFirst());
        var other = batch.getLast();
        assertThat(other.draft().grainEvidence()).isNotNull();
        sql.execute("ALTER TABLE ev_fix DROP PRIMARY KEY");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> publish(other))
                .isInstanceOf(io.staffos.common.BiException.class);
        assertThat(fx.semantics.current(ModelingFixture.SAM).dataset(other.key())).isEmpty();
    }

    @Test
    void removedGrainPreventsAutomaticSharingEvenWithAnIntactForeignKey() {
        facts();
        var batch = drafts(tables(), "ev_make", "ev_fix");
        var first = publish(batch.getFirst());
        var row = batch.getLast();
        var edited = row.draft().withGrainEvidence(null);
        var next = publish(fx.service.save("acme", "sam", row.key(), edited, row.version()));
        assertThat(group(next, "wing")).isNotEqualTo(group(first, "wing"));
        assertThat(group(next, "state_key")).isNotEqualTo(group(first, "state_code"));
    }

    @Test
    void ambiguousRolesAndReversedCodesCannotBeResolvedBySynonyms() {
        facts();
        sql.execute("COMMENT ON COLUMN ev_fix.district_key IS '展位编号'");
        sql.execute("COMMENT ON COLUMN ev_fix.stand_code IS '展位编号'");
        sql.execute("COMMENT ON COLUMN ev_fix.state_key IS '登记状态：P-正常 S-暂停'");
        var batch = drafts(tables(), "ev_make", "ev_fix");
        var a = publish(batch.getFirst());
        var b = publish(batch.getLast());
        assertThat(group(b, "wing")).isNotEqualTo(group(a, "wing"));
        assertThat(group(b, "state_key")).isNotEqualTo(group(a, "state_code"));
    }
}

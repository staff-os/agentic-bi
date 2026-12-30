package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatabasePlanner.Candidate;
import io.staffos.modeling.SemanticInference.Mode;
import io.staffos.modeling.SemanticInference.Stats;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SemanticInferenceTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ModelingFixture fx = new ModelingFixture();
    private final JdbcTemplate sql = new JdbcTemplate(fx.h2);
    private final List<Stats> reports = new ArrayList<>();
    private final List<String> calls = new ArrayList<>();
    private List<TableMeta> tables;

    @Test
    void attributeContradictionsOverrideEvenAnAgreedTranslation() {
        var origin = new SemanticSubject.Origin("base", "x", SemanticSubject.Kind.DIMENSION, "");
        var source =
                new SemanticSubject(
                        "a",
                        "x",
                        "器材种类",
                        "",
                        SemanticSubject.Kind.DIMENSION,
                        origin,
                        "器材种类",
                        "device type");
        assertThat(source.consistent("Equipment category")).isTrue();
        assertThat(source.consistent("器材等级")).isFalse();
        assertThat(source.consistent("EQUIPMENT STATE")).isFalse();
        var conflict =
                new SemanticSubject(
                        "a",
                        "y",
                        "库位名称",
                        "",
                        SemanticSubject.Kind.DIMENSION,
                        origin,
                        "库位名称",
                        "bin code");
        assertThat(conflict.consistent("库房全称")).isFalse();
        assertThat(source.consistent("prototype")).isTrue();
    }

    @BeforeEach
    void prepare() {
        sql.execute(
                "CREATE TABLE rig_log(log_id INT PRIMARY KEY,capture_day DATE, pier_kind VARCHAR,"
                        + " haul_fee DECIMAL(12,2), client_phone VARCHAR)");
        sql.execute("COMMENT ON COLUMN rig_log.haul_fee IS '拖运费用（元）'");
        sql.execute("COMMENT ON COLUMN rig_log.pier_kind IS '泊位类别'");
        sql.execute("COMMENT ON COLUMN rig_log.client_phone IS '联系号码'");
        sql.execute(
                "INSERT INTO rig_log VALUES(1,CURRENT_DATE,'never-send-row',5,'private-value')");
        fx.dataSources.sync("*", "warehouse");
        tables =
                fx.dataSources.tables("acme", "warehouse").stream()
                        .filter(t -> t.name().equals("rig_log"))
                        .toList();
    }

    @AfterEach
    void close() {
        fx.close();
    }

    private DatabasePlanner planner(Mode mode, SemanticInference.Model model) {
        return new DatabasePlanner(
                fx.service,
                fx.dataSources,
                fx.semantics,
                new SemanticInference(mode, model, reports::add));
    }

    private DatabasePlanner planner(Mode mode) {
        return planner(
                mode,
                (scope, system, request) -> {
                    calls.add(request);
                    assertThat(scope).isEqualTo(ModelingFixture.SAM);
                    assertThat(request)
                            .doesNotContain(
                                    "rig_log",
                                    "never-send-row",
                                    "private-value",
                                    "phone",
                                    "联系号码",
                                    "hidden-goal",
                                    "log_id",
                                    "sam",
                                    "acme");
                    return predict(request, false);
                });
    }

    private static String predict(String request, boolean wrong) {
        var input = JSON.readTree(request);
        if (input.isArray()) {
            List<Object> terms = new ArrayList<>();
            for (var item : input) {
                boolean money = item.get("kind").asString().equals("MEASURE");
                var aliases = money ? List.of("牵引费", "口令", "平均费用") : List.of("泊位种类", "牵引费率");
                terms.add(List.of(item.get("id").asInt(), item.get("kind").asString(), aliases));
            }
            return JSON.writeValueAsString(terms);
        }
        List<Integer> answers = new ArrayList<>();
        for (var alias : input.get("labels")) {
            boolean amount = alias.asString().equals("牵引费");
            int id = 0;
            for (JsonNode item : input.get("fields")) {
                if (item.get("kind").asString().equals("MEASURE") == (amount != wrong)) {
                    id = item.get("id").asInt();
                }
            }
            answers.add(id);
        }
        return JSON.writeValueAsString(answers);
    }

    private Candidate analyze(DatabasePlanner planner, boolean probe) {
        return planner.analyze(
                        ModelingFixture.SAM,
                        "warehouse",
                        "trade",
                        tables,
                        probe,
                        List.of("hidden-goal"),
                        i -> {})
                .getFirst();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void onlyVerifiedTermsReachReviewedDraftAndPublishedModel(boolean probe) {
        var original = analyze(planner(Mode.OFF), probe);
        assertThat(calls).isEmpty();
        assertThat(analyze(planner(Mode.SHADOW), probe)).isEqualTo(original);
        var result = analyze(planner(Mode.ACTIVE), probe);
        assertThat(result.terms().toString())
                .as("%s %s", calls, reports)
                .contains("牵引费", "泊位种类", "模型建议")
                .doesNotContain("口令", "平均费用", "牵引费率");
        assertThat(result.signature()).isNotEqualTo(original.signature());
        assertThat(result.relations()).isEqualTo(original.relations());
        assertThat(result.metrics()).isEqualTo(original.metrics());
        assertThat(calls).hasSize(4);
        assertThat(reports).allMatch(s -> s.accepted() >= 2 && !s.failed());
        var restarted =
                planner(
                        Mode.ACTIVE,
                        (scope, system, user) -> {
                            throw new AssertionError("确认阶段禁止再次请求模型");
                        });
        var record =
                restarted.apply(
                        ModelingFixture.SAM,
                        "warehouse",
                        "trade",
                        tables,
                        probe,
                        List.of("hidden-goal"),
                        result);
        var metric =
                record.draft().metrics().stream()
                        .filter(m -> m.synonyms().contains("牵引费"))
                        .findFirst()
                        .orElseThrow();
        assertThat(metric.unit()).isEqualTo("元");
        assertThat(record.draft().dimensions()).anyMatch(d -> d.synonyms().contains("泊位种类"));
        assertThat(fx.semantics.current(ModelingFixture.SAM).metric(metric.key())).isEmpty();
        fx.service.publish("acme", "sam", record.key(), record.version());
        assertThat(
                        fx.semantics
                                .current(ModelingFixture.SAM)
                                .metric(metric.key())
                                .orElseThrow()
                                .synonyms())
                .contains("牵引费");
    }

    @Test
    void reverseMatchCannotMoveATermAndCancellationEscapesFallback() {
        var original = analyze(planner(Mode.OFF), true);
        var result = analyze(planner(Mode.ACTIVE, (s, system, u) -> predict(u, true)), true);
        assertThat(result.terms().toString()).doesNotContain("牵引费", "泊位种类");
        assertThat(result.metrics()).isEqualTo(original.metrics());
        var attempts = new AtomicInteger();
        var cancelling =
                planner(
                        Mode.ACTIVE,
                        (s, system, u) -> {
                            attempts.incrementAndGet();
                            return predict(u, false);
                        });
        assertThatThrownBy(() ->
                        cancelling.analyze(
                                ModelingFixture.SAM,
                                "warehouse",
                                "trade",
                                tables,
                                false,
                                List.of(),
                                count -> {
                                    if (attempts.get() > 0) {
                                        throw new IllegalStateException("cancel");
                                    }
                                }))
                .hasMessage("cancel");
        assertThat(attempts).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "boom",
                "[] trailing",
                "[[999,\"DIMENSION\",[]]]",
                "[[1,\"MEASURE\",[]],[1,\"MEASURE\",[]]]",
                "null",
                "[{\"sql\":\"select 1\"}]",
                "[[1.5,\"DIMENSION\",[]]]"
            })
    void invalidRepliesNeverChangeDraft(String value) {
        var original = analyze(planner(Mode.OFF), false);
        assertThat(analyze(planner(Mode.ACTIVE, (s, system, u) -> value), false))
                .isEqualTo(original);
        assertThat(reports).singleElement().matches(Stats::failed);
    }

    @Test
    void unavailableVerifierAndForgedOrDisabledReviewsNeverWriteTerms() {
        var original = analyze(planner(Mode.OFF), true);
        assertThat(
                        analyze(
                                planner(
                                        Mode.ACTIVE,
                                        (s, system, u) -> {
                                            if (u.startsWith("{")) {
                                                throw new IllegalStateException("unavailable");
                                            }
                                            return predict(u, false);
                                        }),
                                true))
                .isEqualTo(original);
        var actual = analyze(planner(Mode.ACTIVE), true);
        var forged =
                JSON.readValue(
                        JSON.writeValueAsString(actual).replace("牵引费", "其他收费"), Candidate.class);
        assertThatThrownBy(() ->
                        planner(Mode.ACTIVE)
                                .apply(
                                        ModelingFixture.SAM,
                                        "warehouse",
                                        "trade",
                                        tables,
                                        true,
                                        List.of("hidden-goal"),
                                        forged))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() ->
                        planner(Mode.OFF)
                                .apply(
                                        ModelingFixture.SAM,
                                        "warehouse",
                                        "trade",
                                        tables,
                                        true,
                                        List.of("hidden-goal"),
                                        actual))
                .isInstanceOf(BiException.class);
    }
}

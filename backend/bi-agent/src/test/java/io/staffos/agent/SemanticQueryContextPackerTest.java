package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ContextRecallBridge;
import io.staffos.agent.nlq.LlmClient;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.SemanticQueryContextPacker;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SemanticQueryContextPackerTest {
    private static final AgentFixture F = new AgentFixture();
    private final Scope sam = DemoModel.steward("sam");

    @Test
    void smallCatalogKeepsAllMetricsAndEnrichesCaliberEvidence() {
        SemanticQueryContextPacker packer = new SemanticQueryContextPacker();
        SemanticModel model = F.semantics.current();

        var packed = packer.pack("上周各渠道GMV", model, sam, ContextRecallBridge.empty());

        assertThat(packed.compacted()).isFalse();
        assertThat(packed.metrics())
                .anySatisfy(m -> {
                    assertThat(m.key()).isEqualTo("gmv");
                    assertThat(m.recallSource()).isEqualTo("lexical");
                    assertThat(m.unit()).isNotBlank();
                });
        String rendered = packer.render(packed);
        assertThat(rendered).contains("gmv：").contains("单位=");
    }

    @Test
    void largeCatalogCompactsDeterministicallyAndPreservesMentionedAndDiscoveryMetrics() {
        SemanticModel base = F.semantics.current();
        Metric gmv = base.metric("gmv").orElseThrow();
        MetricCaliber gmvCaliber = base.caliber(gmv.defaultCaliber()).orElseThrow();
        SemanticModel.Builder builder = base.toBuilder();
        for (int i = 1; i <= 25; i++) {
            String key = "extra_metric_" + String.format("%02d", i);
            String caliberId = key + "@v1";
            builder.putMetric(
                    new Metric(
                            key,
                            "扩展指标" + i,
                            List.of("扩展别名" + i),
                            "测试扩展指标",
                            gmv.domain(),
                            MetricType.ATOMIC,
                            "元",
                            "currency",
                            Polarity.HIGHER_BETTER,
                            caliberId,
                            "sam",
                            List.of(),
                            null));
            builder.putCaliber(
                    new MetricCaliber(
                            caliberId,
                            key,
                            1,
                            gmvCaliber.dataset(),
                            gmvCaliber.aggregation(),
                            null,
                            null,
                            List.of(),
                            gmvCaliber.timeField(),
                            Additivity.ADDITIVE,
                            "测试口径场景" + i,
                            null,
                            null,
                            CaliberStatus.ACTIVE,
                            "sam",
                            null,
                            null,
                            null,
                            null));
        }
        SemanticModel large = builder.build();

        ContextRecallBridge bridge =
                new ContextRecallBridge() {
                    @Override
                    public List<String> recommendMetrics(
                            SemanticModel model, Scope scope, String question) {
                        return List.of("extra_metric_25");
                    }
                };

        SemanticQueryContextPacker packer = new SemanticQueryContextPacker();
        var first = packer.pack("上周各渠道GMV", large, sam, bridge);
        var second = packer.pack("上周各渠道GMV", large, sam, bridge);

        assertThat(first.compacted()).isTrue();
        assertThat(first).isEqualTo(second);
        assertThat(first.metrics())
                .hasSizeLessThanOrEqualTo(SemanticQueryContextPacker.MAX_RECALLED_METRICS);
        assertThat(first.metrics())
                .extracting(SemanticQueryContextPacker.MetricEvidence::key)
                .contains("gmv", "extra_metric_25");
        assertThat(first.recallTraces())
                .contains("lexical:metric:gmv", "discovery:metric:extra_metric_25");
    }

    @Test
    void verifiedExamplesRespectTenantIsolation() {
        SemanticModel base = F.semantics.current();
        VerifiedQuery tenantOne =
                new VerifiedQuery(
                        "vq_t1",
                        "上周各渠道GMV表现",
                        "h1",
                        "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"dimensions\":[\"channel\"]}",
                        List.of("gmv"),
                        List.of("channel"),
                        "sam",
                        1,
                        Instant.now(),
                        VerifiedQueryStatus.ACTIVE,
                        sam.tenant());
        VerifiedQuery otherTenant =
                new VerifiedQuery(
                        "vq_t2",
                        "上周各渠道GMV秘密口径",
                        "h2",
                        "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"]}",
                        List.of("gmv"),
                        List.of(),
                        "other",
                        1,
                        Instant.now(),
                        VerifiedQueryStatus.ACTIVE,
                        "tenant_other");
        SemanticModel model =
                base.toBuilder().putVerifiedQuery(tenantOne).putVerifiedQuery(otherTenant).build();

        var packed =
                new SemanticQueryContextPacker()
                        .pack("上周各渠道GMV情况", model, sam, ContextRecallBridge.empty());

        assertThat(packed.verifiedExamples())
                .extracting(SemanticQueryContextPacker.VerifiedExample::question)
                .contains("上周各渠道GMV表现")
                .doesNotContain("上周各渠道GMV秘密口径");
        var denied =
                new ContextRecallBridge() {
                    @Override
                    public boolean allowsExample(
                            SemanticModel current,
                            Scope scope,
                            io.staffos.query.protocol.SemanticQuery query) {
                        return false;
                    }
                };
        var blocked = new SemanticQueryContextPacker().pack("上周各渠道GMV情况", model, sam, denied);
        assertThat(blocked.verifiedExamples()).isEmpty();
        assertThat(new SemanticQueryContextPacker().render(blocked))
                .contains("数据集=ds_trade", "可加性=")
                .doesNotContain("上周各渠道GMV表现");
    }

    @Test
    void sensitiveDimensionNeverEmitsSampleValuesOrFallbackNotes() {
        SemanticModel base = F.semantics.current();
        Dimension secretDim =
                new Dimension(
                        "secret_code",
                        "机密编号",
                        List.of(),
                        "trade",
                        DimensionType.NORMAL,
                        null,
                        List.of(new Dimension.DimensionValue("SECRET_001", List.of())));
        Dataset ds = base.datasets().iterator().next();
        List<DatasetField> fields = new java.util.ArrayList<>(ds.fields());
        fields.add(
                new DatasetField(
                        "secret_code_col",
                        ds.baseAlias() + ".secret_code",
                        "VARCHAR",
                        SemanticType.DIMENSION,
                        2,
                        "secret_code",
                        "机密编号",
                        List.of(ds.baseAlias())));
        Dataset updated =
                new Dataset(
                        ds.key(),
                        ds.name(),
                        ds.domain(),
                        ds.type(),
                        ds.grain(),
                        ds.dataSource(),
                        ds.baseTable(),
                        ds.baseAlias(),
                        ds.joins(),
                        ds.timeField(),
                        ds.freshnessSla(),
                        fields,
                        ds.baseSql(),
                        null,
                        List.of());
        SemanticModel model = base.toBuilder().putDimension(secretDim).putDataset(updated).build();

        ContextRecallBridge bridge =
                new ContextRecallBridge() {
                    @Override
                    public Map<String, String> fallbackNotes(
                            SemanticModel model, Scope scope, Set<String> dimensionKeys) {
                        return Map.of("secret_code", "不应泄露的兜底值");
                    }
                };

        var packed = new SemanticQueryContextPacker().pack("机密编号", model, sam, bridge);
        var dim =
                packed.dimensions().stream()
                        .filter(d -> d.key().equals("secret_code"))
                        .findFirst()
                        .orElseThrow();

        assertThat(dim.sampleValues()).isEmpty();
        assertThat(dim.fallbackNote()).isEmpty();
    }

    @Test
    void llmQuestionParserUsesPackedEvidenceInSystemPrompt() {
        AtomicReference<String> capturedSystem = new AtomicReference<>();
        LlmClient stub =
                (system, user) -> {
                    capturedSystem.set(system);
                    return "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"time\":{\"range\":\"last_week\"}}";
                };
        LlmQuestionParser parser =
                new LlmQuestionParser(
                        stub,
                        F.queries,
                        new RuleBasedQuestionParser(F.queries),
                        new SemanticQueryContextPacker(),
                        new ContextRecallBridge() {
                            @Override
                            public Map<String, String> fallbackNotes(
                                    SemanticModel model, Scope scope, Set<String> dimensionKeys) {
                                return Map.of("channel", "含兜底码 UNKNOWN");
                            }
                        });

        parser.parse("上周整体成交盘子", F.semantics.current(), sam);

        assertThat(capturedSystem.get()).isNotNull();
        assertThat(capturedSystem.get()).contains("候选证据").contains("含兜底码 UNKNOWN");
    }
}

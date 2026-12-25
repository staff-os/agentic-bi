package io.staffos.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import java.util.List;
import org.junit.jupiter.api.Test;

class SkillRegistryTest {
    private final BuiltinTools tools = new BuiltinTools();
    private final SkillLoader loader = new SkillLoader();

    @Test
    void bundledLibraryIsConsistent() {
        SkillRegistry registry = new SkillRegistry(SkillRegistry.loadClasspath(), tools);
        assertThat(registry.skills()).hasSize(9);
        assertThat(registry.skills())
                .extracting(Skill::tier)
                .contains(
                        SkillTier.ATOMIC, SkillTier.COMPOSITE, SkillTier.SCENARIO, SkillTier.META);
        Skill attribution = registry.skill("anomaly-attribution").orElseThrow();
        assertThat(attribution.requiresConfirmation()).isFalse();
        assertThat(attribution.plan())
                .extracting(PlanStep::id)
                .containsExactly("confirm", "parts", "drill", "path", "events", "report");
        assertThat(attribution.plan().get(1).forEach()).isEqualTo("composed");
        assertThat(attribution.plan().get(2).forEach()).isEqualTo("dimensions");
        assertThat(attribution.body()).contains("异动归因");
    }

    @Test
    void matchesScenarioSkillsByTrigger() {
        SkillRegistry registry = new SkillRegistry(SkillRegistry.loadClasspath(), tools);
        assertThat(registry.match("为什么上周华东 GMV 下滑了", SkillTier.SCENARIO))
                .extracting(Skill::name)
                .containsExactly("anomaly-attribution");
        assertThat(registry.match("生成上周经营周报", SkillTier.SCENARIO))
                .extracting(Skill::name)
                .first()
                .isEqualTo("weekly-business-report");
        assertThat(registry.match("上周 GMV 是多少", SkillTier.SCENARIO)).isEmpty();
    }

    @Test
    void rejectsBrokenSkills() {
        Skill unknownTool =
                loader.parse(
                        "---\n"
                                + "name: x-skill\n"
                                + "tier: atomic\n"
                                + "version: 1.0.0\n"
                                + "description: d\n"
                                + "tools: [nope]\n"
                                + "---\n"
                                + "body",
                        "x");
        assertThatThrownBy(() -> new SkillRegistry(List.of(unknownTool), tools))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e ->
                                assertThat(e.details().get("problems").toString())
                                        .contains("unknown tool nope"));

        Skill forward =
                loader.parse(
                        """
                        ---
                        name: y-skill
                        tier: scenario
                        version: 1.0.0
                        description: d
                        tools: [metric_change, event_recall]
                        plan:
                          - {id: a, title: A, tool: metric_change, dependsOn: [b]}
                          - {id: b, title: B, tool: event_recall, forEach: missing}
                          - {id: c, title: C, tool: write_report}
                        ---
                        body
                        """,
                        "y");
        assertThatThrownBy(() -> new SkillRegistry(List.of(forward), tools))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e ->
                                assertThat(e.details().get("problems").toString())
                                        .contains("depends on b which is not an earlier step")
                                        .contains("forEach variable missing")
                                        .contains("tool write_report is not declared"));
    }

    @Test
    void rejectsMalformedFrontMatter() {
        assertThatThrownBy(() -> loader.parse("no front matter", "a"))
                .hasMessageContaining("front matter");
        assertThatThrownBy(() ->
                        loader.parse(
                                "---\n"
                                        + "name: Bad Name\n"
                                        + "tier: atomic\n"
                                        + "version: 1.0.0\n"
                                        + "description: d\n"
                                        + "---\n",
                                "b"))
                .hasMessageContaining("name");
        assertThatThrownBy(() ->
                        loader.parse(
                                "---\n"
                                        + "name: ok-name\n"
                                        + "tier: atomic\n"
                                        + "version: 1\n"
                                        + "description: d\n"
                                        + "---\n",
                                "c"))
                .hasMessageContaining("version");
        assertThatThrownBy(() ->
                        loader.parse(
                                "---\n"
                                        + "name: ok-name\n"
                                        + "tier: scenario\n"
                                        + "version: 1.0.0\n"
                                        + "description: d\n"
                                        + "---\n",
                                "d"))
                .hasMessageContaining("plan template");
        assertThatThrownBy(() ->
                        loader.parse(
                                "---\n"
                                        + "name: ok-name\n"
                                        + "tier: atomic\n"
                                        + "version: 1.0.0\n"
                                        + "description: d\n"
                                        + "extra: 1\n"
                                        + "---\n",
                                "e"))
                .isInstanceOf(BiException.class);
    }
}

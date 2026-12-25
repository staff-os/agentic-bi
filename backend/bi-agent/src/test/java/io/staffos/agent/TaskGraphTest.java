package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.plan.NodeStatus;
import io.staffos.agent.plan.Planner;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.plan.TaskNode;
import io.staffos.common.BiException;
import io.staffos.skill.BuiltinTools;
import io.staffos.skill.SkillRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TaskGraphTest {
    private final SkillRegistry skills =
            new SkillRegistry(SkillRegistry.loadClasspath(), new BuiltinTools());

    private TaskGraph attribution() {
        return new Planner()
                .plan(
                        skills.skill("anomaly-attribution").orElseThrow(),
                        Map.of(
                                "dimensions",
                                List.of("area", "channel"),
                                "metric",
                                "gmv",
                                "metric_name",
                                "GMV",
                                "range",
                                "last_week",
                                "compare",
                                "wow",
                                "compare_label",
                                "周环比"));
    }

    private static TaskNode node(String id, String... deps) {
        return new TaskNode(
                id, id, id, "event_recall", Map.of(), List.of(deps), NodeStatus.TODO, null, null);
    }

    @Test
    void expandsTemplatesPerDimension() {
        TaskGraph g = attribution();
        assertThat(g.nodes())
                .extracting(TaskNode::id)
                .containsExactly("confirm", "drill:area", "drill:channel", "events", "report");
        assertThat(g.node("report").dependsOn())
                .containsExactly("drill:area", "drill:channel", "events");
        assertThat(g.node("drill:channel").params())
                .containsEntry("dimension", "channel")
                .containsEntry("compare", "wow");
        assertThat(g.node("confirm").title()).isEqualTo("确认 GMV 的周环比变化");
        assertThat(g.node("confirm").params()).containsEntry("halt_if_flat", true);
        assertThat(g.ready()).extracting(TaskNode::id).containsExactly("confirm");
    }

    @Test
    void rejectsCyclesAndUnknownDependencies() {
        assertThatThrownBy(() -> new TaskGraph("p", "s", List.of(node("a", "b"), node("b", "a"))))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("cycle");
        assertThatThrownBy(() -> new TaskGraph("p", "s", List.of(node("a", "x"))))
                .hasMessageContaining("unknown node x");
    }

    @Test
    void editingResetsOnlyDownstreamNodes() {
        TaskGraph g =
                new TaskGraph(
                        "p",
                        "s",
                        List.of(node("a"), node("b", "a"), node("c", "a"), node("d", "b")));
        for (String id : List.of("a", "b", "c", "d")) {
            g.edit(id, Map.of()); // still TODO; exercise the API
        }
        // Simulate a finished run through the public surface: mark via a tiny executor-free path.
        TaskGraph done =
                new TaskGraph(
                        "p",
                        "s",
                        List.of(
                                new TaskNode(
                                        "a",
                                        "a",
                                        "a",
                                        "t",
                                        Map.of(),
                                        List.of(),
                                        NodeStatus.DONE,
                                        "ok",
                                        null),
                                new TaskNode(
                                        "b",
                                        "b",
                                        "b",
                                        "t",
                                        Map.of(),
                                        List.of("a"),
                                        NodeStatus.DONE,
                                        "ok",
                                        null),
                                new TaskNode(
                                        "c",
                                        "c",
                                        "c",
                                        "t",
                                        Map.of(),
                                        List.of("a"),
                                        NodeStatus.DONE,
                                        "ok",
                                        null),
                                new TaskNode(
                                        "d",
                                        "d",
                                        "d",
                                        "t",
                                        Map.of(),
                                        List.of("b"),
                                        NodeStatus.DONE,
                                        "ok",
                                        null)));
        List<String> reset = done.edit("b", Map.of("dimension", "province"));
        assertThat(reset).containsExactly("d");
        assertThat(done.node("b").status()).isEqualTo(NodeStatus.TODO);
        assertThat(done.node("b").params()).containsEntry("dimension", "province");
        assertThat(done.node("c").status()).isEqualTo(NodeStatus.DONE);
        assertThat(done.ready()).extracting(TaskNode::id).containsExactly("b");
    }

    @Test
    void addingAndRemovingNodesRewiresDependents() {
        TaskGraph g = attribution();
        TaskNode extra =
                new TaskNode(
                        "drill:province",
                        "drill",
                        "按省份",
                        "dimension_drilldown",
                        Map.of("dimension", "province"),
                        List.of("confirm"),
                        NodeStatus.TODO,
                        null,
                        null);
        g.add(extra, "drill:area");
        assertThat(g.node("report").dependsOn()).contains("drill:province");
        g.remove("drill:area");
        assertThat(g.node("report").dependsOn()).doesNotContain("drill:area");
        assertThatThrownBy(() -> g.add(extra, null)).hasMessageContaining("already exists");
    }
}

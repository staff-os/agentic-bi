package io.staffos.agent.plan;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A plan as a DAG of task nodes. Thread-safe: the executor updates node states from worker threads
 * while the API reads snapshots. Editing a node resets it and everything downstream to TODO, so
 * only affected work runs again.
 */
public final class TaskGraph {
    private final String id;
    private final String skill;
    private final Map<String, TaskNode> nodes = new LinkedHashMap<>();

    private static final List<String> RELATIVE = List.of("range", "n");
    private static final List<String> DATES = List.of("start", "end");

    /** The parameters that say which period a step covers. */
    public static final List<String> PERIOD = List.of("range", "n", "start", "end");

    public TaskGraph(String id, String skill, List<TaskNode> nodes) {
        this.id = id;
        this.skill = skill;
        nodes.forEach(n -> this.nodes.put(n.id(), n));
        validate();
    }

    public String id() {
        return id;
    }

    public String skill() {
        return skill;
    }

    public synchronized List<TaskNode> nodes() {
        return List.copyOf(nodes.values());
    }

    public synchronized TaskNode node(String nodeId) {
        TaskNode n = nodes.get(nodeId);
        if (n == null) {
            throw new BiException(ErrorCode.NOT_FOUND, "No node " + nodeId + " in plan " + id);
        }
        return n;
    }

    /** TODO nodes whose dependencies are all done. */
    public synchronized List<TaskNode> ready() {
        return nodes.values().stream()
                .filter(n -> n.status() == NodeStatus.TODO)
                .filter(n ->
                        n.dependsOn().stream()
                                .allMatch(d -> nodes.get(d).status() == NodeStatus.DONE))
                .toList();
    }

    public synchronized boolean finished() {
        return nodes.values().stream()
                .noneMatch(
                        n -> n.status() == NodeStatus.TODO || n.status() == NodeStatus.IN_PROGRESS);
    }

    synchronized void start(String nodeId) {
        nodes.put(nodeId, node(nodeId).with(NodeStatus.IN_PROGRESS, null, null));
    }

    synchronized void done(String nodeId, String summary) {
        nodes.put(nodeId, node(nodeId).with(NodeStatus.DONE, summary, null));
    }

    /** Marks a node failed and abandons everything downstream; returns the abandoned ids. */
    synchronized List<String> fail(String nodeId, String error) {
        nodes.put(nodeId, node(nodeId).with(NodeStatus.FAILED, null, error));
        List<String> abandoned = new ArrayList<>();
        for (String d : downstream(nodeId)) {
            TaskNode n = nodes.get(d);
            if (n.status() == NodeStatus.TODO) {
                nodes.put(d, n.with(NodeStatus.ABANDONED, null, "上游节点 " + nodeId + " 失败"));
                abandoned.add(d);
            }
        }
        return abandoned;
    }

    /** 仅在调度线程停止接收结果后调用，保留先前已完成的节点。 */
    public synchronized List<String> stop(String why) {
        List<String> stopped = new ArrayList<>();
        nodes.replaceAll((id, n) -> {
            if (n.status() != NodeStatus.TODO && n.status() != NodeStatus.IN_PROGRESS) {
                return n;
            }
            stopped.add(id);
            return n.with(NodeStatus.ABANDONED, null, why);
        });
        return stopped;
    }

    /** Abandons every TODO node (e.g. when the first step finds nothing to explain). */
    synchronized List<String> abandonPending(String why) {
        List<String> abandoned = new ArrayList<>();
        for (TaskNode n : List.copyOf(nodes.values())) {
            if (n.status() == NodeStatus.TODO) {
                nodes.put(n.id(), n.with(NodeStatus.ABANDONED, null, why));
                abandoned.add(n.id());
            }
        }
        return abandoned;
    }

    /** Changes a node's parameters; it and all downstream nodes go back to TODO. */
    public synchronized List<String> edit(String nodeId, Map<String, Object> params) {
        TaskNode n = node(nodeId);
        if (n.status() == NodeStatus.IN_PROGRESS) {
            throw new BiException(ErrorCode.CONFLICT, "Node " + nodeId + " is running");
        }
        Map<String, Object> merged = new LinkedHashMap<>(n.params());
        if (PERIOD.stream().anyMatch(params::containsKey)) {
            // 相对时间和起止日期只能留一种，否则分不清该统计哪一段。
            (params.containsKey("start") || params.containsKey("end") ? RELATIVE : DATES)
                    .forEach(merged::remove);
        }
        merged.putAll(params);
        nodes.put(
                nodeId,
                new TaskNode(
                        n.id(),
                        n.step(),
                        n.title(),
                        n.tool(),
                        merged,
                        n.dependsOn(),
                        NodeStatus.TODO,
                        null,
                        null));
        return resetDownstream(nodeId);
    }

    /** Adds a node; nodes depending on {@code joinInto} wait for it too. */
    public synchronized void add(TaskNode node, @Nullable String joinInto) {
        if (nodes.containsKey(node.id())) {
            throw new BiException(ErrorCode.CONFLICT, "Node " + node.id() + " already exists");
        }
        nodes.put(node.id(), node);
        if (joinInto != null) {
            for (TaskNode n : List.copyOf(nodes.values())) {
                if (n.dependsOn().contains(joinInto) && !n.id().equals(node.id())) {
                    List<String> deps = new ArrayList<>(n.dependsOn());
                    deps.add(node.id());
                    nodes.put(
                            n.id(),
                            new TaskNode(
                                    n.id(),
                                    n.step(),
                                    n.title(),
                                    n.tool(),
                                    n.params(),
                                    deps,
                                    NodeStatus.TODO,
                                    null,
                                    null));
                    resetDownstream(n.id());
                }
            }
        }
        validate();
    }

    /** Removes a node that has not run; dependents stop waiting for it and are reset. */
    public synchronized void remove(String nodeId) {
        TaskNode n = node(nodeId);
        if (n.status() == NodeStatus.IN_PROGRESS) {
            throw new BiException(ErrorCode.CONFLICT, "Node " + nodeId + " is running");
        }
        nodes.remove(nodeId);
        for (TaskNode o : List.copyOf(nodes.values())) {
            if (o.dependsOn().contains(nodeId)) {
                List<String> deps = new ArrayList<>(o.dependsOn());
                deps.remove(nodeId);
                nodes.put(
                        o.id(),
                        new TaskNode(
                                o.id(),
                                o.step(),
                                o.title(),
                                o.tool(),
                                o.params(),
                                deps,
                                NodeStatus.TODO,
                                null,
                                null));
                resetDownstream(o.id());
            }
        }
    }

    private List<String> resetDownstream(String nodeId) {
        List<String> reset = new ArrayList<>();
        for (String d : downstream(nodeId)) {
            TaskNode n = nodes.get(d);
            if (n.status() != NodeStatus.TODO) {
                nodes.put(d, n.with(NodeStatus.TODO, null, null));
                reset.add(d);
            }
        }
        return reset;
    }

    private Set<String> downstream(String nodeId) {
        Map<String, List<String>> children = new HashMap<>();
        nodes.values()
                .forEach(n ->
                        n.dependsOn()
                                .forEach(d ->
                                        children.computeIfAbsent(d, k -> new ArrayList<>())
                                                .add(n.id())));
        Set<String> out = new HashSet<>();
        Deque<String> todo = new ArrayDeque<>(children.getOrDefault(nodeId, List.of()));
        while (!todo.isEmpty()) {
            String c = todo.pop();
            if (out.add(c)) {
                todo.addAll(children.getOrDefault(c, List.of()));
            }
        }
        return out;
    }

    private void validate() {
        for (TaskNode n : nodes.values()) {
            for (String d : n.dependsOn()) {
                if (!nodes.containsKey(d)) {
                    throw new BiException(
                            ErrorCode.INVALID_QUERY, n.id() + " depends on unknown node " + d);
                }
            }
        }
        Map<String, Integer> state = new HashMap<>();
        for (String n : nodes.keySet()) {
            if (cycle(n, state)) {
                throw new BiException(
                        ErrorCode.INVALID_QUERY, "Plan " + id + " has a cycle through " + n);
            }
        }
    }

    private boolean cycle(String n, Map<String, Integer> state) {
        Integer s = state.get(n);
        if (s != null) {
            return s == 1;
        }
        state.put(n, 1);
        for (String d : nodes.get(n).dependsOn()) {
            if (cycle(d, state)) {
                return true;
            }
        }
        state.put(n, 2);
        return false;
    }
}

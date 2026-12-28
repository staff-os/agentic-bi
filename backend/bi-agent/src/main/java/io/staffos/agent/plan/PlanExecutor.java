package io.staffos.agent.plan;

import io.staffos.agent.tool.ToolBox;
import io.staffos.agent.tool.ToolCall;
import io.staffos.agent.tool.ToolOutput;
import io.staffos.common.BiException;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Stage;
import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.result.QueryChecks;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Runs a task graph: every ready node starts at once on its own virtual thread; a failed node
 * abandons its downstream; a node that halts the plan abandons everything still pending. Outputs of
 * nodes already done (from an earlier run) are kept, so after an edit only reset nodes run.
 */
public final class PlanExecutor {
    private final ToolBox tools;
    private final ExecutorService executor;
    private final Duration nodeTimeout;

    public PlanExecutor(ToolBox tools, ExecutorService executor, Duration nodeTimeout) {
        this.tools = tools;
        this.executor = executor;
        this.nodeTimeout = nodeTimeout;
    }

    /**
     * Runs until no node can make progress.
     *
     * @param graph the plan
     * @param outputs outputs by node id; read for done nodes and updated as nodes finish
     * @param scope the user
     * @param filters question filters applied to every query
     * @param listener state change callback
     */
    public void run(
            TaskGraph graph,
            Map<String, ToolOutput> outputs,
            Scope scope,
            @Nullable FilterNode filters,
            PlanListener listener) {
        run(graph, outputs, scope, filters, listener, () -> false);
    }

    /** 只由调度线程更新节点，取消后丢弃已提交任务的迟到结果。 */
    public void run(
            TaskGraph graph,
            Map<String, ToolOutput> outputs,
            Scope scope,
            @Nullable FilterNode filters,
            PlanListener listener,
            BooleanSupplier stopping) {
        CompletionService<Map.Entry<String, ToolOutput>> done =
                new ExecutorCompletionService<>(executor);
        Map<Future<Map.Entry<String, ToolOutput>>, String> inflight = new HashMap<>();
        try {
            while (true) {
                for (TaskNode node : graph.ready()) {
                    if (stopping.getAsBoolean()) {
                        return;
                    }
                    graph.start(node.id());
                    listener.started(graph.node(node.id()));
                    Map<String, ToolOutput> upstream = new LinkedHashMap<>();
                    for (TaskNode n : graph.nodes()) {
                        if (n.status() == NodeStatus.DONE && outputs.containsKey(n.id())) {
                            upstream.put(n.id(), outputs.get(n.id()));
                        }
                    }
                    if (stopping.getAsBoolean()) {
                        return;
                    }
                    ToolCall call =
                            new ToolCall(node.id(), node.params(), scope, filters, upstream);
                    inflight.put(
                            done.submit(
                                    OperationContext.callable(() ->
                                            OperationContext.measure(
                                                    Stage.NODE, () -> execute(node, call)))),
                            node.id());
                }
                if (inflight.isEmpty()) {
                    return;
                }
                Future<Map.Entry<String, ToolOutput>> f;
                try {
                    long deadline = System.nanoTime() + nodeTimeout.toNanos();
                    do {
                        long remaining = deadline - System.nanoTime();
                        f =
                                done.poll(
                                        Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(150)),
                                        TimeUnit.NANOSECONDS);
                        if (stopping.getAsBoolean()) {
                            return;
                        }
                    } while (f == null && System.nanoTime() < deadline);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (f == null) {
                    for (Map.Entry<Future<Map.Entry<String, ToolOutput>>, String> e :
                            inflight.entrySet()) {
                        e.getKey().cancel(true);
                        fail(graph, e.getValue(), "超时（" + nodeTimeout.toSeconds() + "s）", listener);
                    }
                    inflight.clear();
                    continue;
                }
                String nodeId = inflight.remove(f);
                try {
                    ToolOutput out = f.get().getValue();
                    outputs.put(nodeId, out);
                    graph.done(nodeId, out.progress());
                    listener.done(graph.node(nodeId), out);
                    if (out.halt()) {
                        List<String> abandoned = graph.abandonPending(out.summary());
                        if (!abandoned.isEmpty()) {
                            listener.abandoned(abandoned, out.summary());
                        }
                    }
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    String msg =
                            cause instanceof BiException be
                                    ? be.code() + ": " + be.getMessage()
                                    : String.valueOf(cause);
                    fail(graph, nodeId, msg, listener);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } finally {
            inflight.keySet().forEach(x -> x.cancel(true));
        }
    }

    private Map.Entry<String, ToolOutput> execute(TaskNode node, ToolCall call) {
        try (var read = QueryChecks.start()) {
            var out = tools.tool(node.tool()).run(call);
            return Map.entry(node.id(), out.checked(read.probes()));
        }
    }

    private static void fail(TaskGraph graph, String nodeId, String msg, PlanListener listener) {
        List<String> abandoned = graph.fail(nodeId, msg);
        listener.failed(graph.node(nodeId), msg);
        if (!abandoned.isEmpty()) {
            listener.abandoned(abandoned, "上游节点 " + nodeId + " 失败");
        }
    }
}

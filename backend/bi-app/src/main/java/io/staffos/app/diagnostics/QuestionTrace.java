package io.staffos.app.diagnostics;

import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Stage;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;

/** 每次操作独立采样。只使用固定分类，不保留业务载荷。 */
final class QuestionTrace {
    private static final SecureRandom IDS = new SecureRandom();
    private static final int MAX_SPANS = 192;
    private static final Set<String> ENTRIES = Set.of("ASK", "CONFIRM", "REANALYZE", "EDIT");
    private static final Set<String> RESULTS =
            Set.of("COMPLETED", "FAILED", "STOPPED", "TIMEOUT", "REJECTED");

    record Key(String traceId, String rootSpanId, boolean sampled) {
        boolean valid() {
            return traceId != null
                    && rootSpanId != null
                    && traceId.matches("[0-9a-f]{32}")
                    && rootSpanId.matches("[0-9a-f]{16}");
        }
    }

    record Segment(
            String id, String parent, String name, int kind, long start, long end, String result) {}

    private final TraceSink sink;
    private final Key initial;
    private final String upstream;
    private final String entry;
    private final long start = epoch(Instant.now());
    private final long tick = System.nanoTime();
    private final List<Segment> parts = new ArrayList<>();
    private int reserved;
    private boolean ended;
    private boolean failed;

    QuestionTrace(TraceSink sink, String entry, @Nullable String parent) {
        this.sink = sink;
        this.entry = ENTRIES.contains(entry) ? entry : "OPERATION";
        boolean sample = ThreadLocalRandom.current().nextInt(100) < sink.percent;
        boolean trusted =
                parent != null
                        && parent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]")
                        && !parent.substring(3, 35).equals("0".repeat(32))
                        && !parent.substring(36, 52).equals("0".repeat(16));
        upstream = trusted ? parent.substring(36, 52) : "";
        initial =
                new Key(
                        trusted ? parent.substring(3, 35) : id(16),
                        id(8),
                        sample || trusted && parent.endsWith("01"));
    }

    static String id(int n) {
        byte[] bytes = new byte[n];
        IDS.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    static long epoch(Instant at) {
        return at.getEpochSecond() * 1000000000L + at.getNano();
    }

    private long now() {
        return start + (System.nanoTime() - tick);
    }

    private final class Part implements OperationContext.Span {
        private final String part = id(8);
        private final String parent;
        private final Stage stage;
        private final long began = now();

        private Part(Stage stage, String parent) {
            this.stage = stage;
            this.parent = parent;
        }

        public @Nullable String header() {
            return propagate(part);
        }

        public void end(String result) {
            var code =
                    switch (result) {
                        case "ok" -> "OK";
                        case "timeout" -> "TIMEOUT";
                        default -> "ERROR";
                    };
            add(
                    new Segment(
                            part,
                            parent,
                            "bi." + stage.name(),
                            stage == Stage.MODEL ? 3 : 1,
                            began,
                            now(),
                            code));
        }
    }

    synchronized OperationContext.@Nullable Span begin(
            Stage stage, OperationContext.@Nullable Span parent) {
        if (ended) {
            return null;
        }
        if (reserved++ >= MAX_SPANS) {
            if (reserved == MAX_SPANS + 1) {
                sink.loss("span_limit");
            }
            return null;
        }
        return new Part(stage, parent instanceof Part p ? p.part : initial.rootSpanId());
    }

    private synchronized void add(Segment segment) {
        if (!ended) {
            parts.add(segment);
            failed |= !"OK".equals(segment.result());
        }
    }

    private @Nullable String propagate(String id) {
        if (!sink.propagate) {
            return null;
        }
        return "00-" + initial.traceId() + "-" + id + (initial.sampled() ? "-01" : "-00");
    }

    @Nullable String header() {
        return propagate(initial.rootSpanId());
    }

    synchronized Key key(String state, boolean late, boolean fallback) {
        boolean keep =
                initial.sampled()
                        || failed
                        || late
                        || fallback
                        || "REJECTED".equals(state)
                        || "FAILED".equals(state)
                        || "TIMEOUT".equals(state);
        return new Key(initial.traceId(), initial.rootSpanId(), keep);
    }

    synchronized void close(Operation.Snapshot result) {
        if (ended) {
            return;
        }
        ended = true;
        var key = result.facts().trace();
        if (key == null) {
            return;
        }
        String code = RESULTS.contains(result.status()) ? result.status() : "UNKNOWN";
        var root =
                new Segment(initial.rootSpanId(), upstream, "bi." + entry, 2, start, now(), code);
        // 派发可能在另一线程完成，单独关闭，不能借用请求线程的当前段。
        var dispatch =
                result.stages().stream().filter(s -> "DISPATCH".equals(s.stage())).findFirst();
        dispatch.ifPresent(step ->
                parts.add(
                        new Segment(
                                id(8),
                                root.id(),
                                "bi.DISPATCH",
                                1,
                                start,
                                Math.min(root.end(), start + step.elapsedMs() * 1000000L),
                                step.failed() ? "ERROR" : "OK")));
        parts.add(root);
        sink.send(key, List.copyOf(parts));
    }
}

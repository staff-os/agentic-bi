package io.staffos.agent;

import io.staffos.agent.tool.ToolCall;
import io.staffos.agent.tool.ToolOutput;
import io.staffos.query.protocol.FilterNode;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Cause;
import io.staffos.review.Evidence;
import io.staffos.review.Period;
import io.staffos.review.ReviewAgent;
import io.staffos.review.ReviewInput;
import io.staffos.review.ReviewResult;
import io.staffos.review.Shape;
import io.staffos.review.Structure;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 问数、周期报告和告警共用的审查入口。数字、引用和日期始终核对，归因逻辑按模式核对。 */
public final class Reviews {
    /** 归因逻辑检查的模式。影子模式只统计，不改变审查结果。 */
    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }

    /** 报告从哪里来。 */
    public enum Entry {
        CHAT,
        REPORT,
        ALERT
    }

    /** 每次归因逻辑检查的结果。 */
    @FunctionalInterface
    public interface Observer {
        void observe(Entry entry, Mode mode, Structure found);
    }

    private final ReviewAgent reviewer;
    private volatile Mode mode = Mode.ACTIVE;
    private volatile Observer observer = (entry, used, found) -> {};

    Reviews(ReviewAgent reviewer) {
        this.reviewer = reviewer;
    }

    void use(Mode next, Observer to) {
        observer = to;
        mode = next;
    }

    /**
     * 审查一份报告。
     *
     * @param outputs 计划各步骤的输出
     * @param filters 问题的筛选条件
     * @param asked 要求的日期，没有写明时为空
     */
    @Nullable ReviewResult review(
            Entry entry,
            @Nullable AnalysisReport report,
            Map<String, ToolOutput> outputs,
            @Nullable FilterNode filters,
            @Nullable Period asked) {
        if (report == null) {
            return null;
        }
        // 告警没有人查看分析过程，拦下的后果只是不附结论，因此始终核对。
        Mode used = entry == Entry.ALERT ? Mode.ACTIVE : mode;
        if (used == Mode.OFF) {
            return reviewer.review(report, asked);
        }
        ReviewInput input = input(report, outputs, filters, asked);
        observer.observe(entry, used, reviewer.structure(input));
        return used == Mode.ACTIVE ? reviewer.review(input) : reviewer.review(report, asked);
    }

    private static ReviewInput input(
            AnalysisReport report,
            Map<String, ToolOutput> outputs,
            @Nullable FilterNode filters,
            @Nullable Period asked) {
        List<Shape> shapes = new ArrayList<>();
        List<Evidence> supporting = new ArrayList<>();
        List<Cause> causes = new ArrayList<>();
        for (ToolOutput out : outputs.values()) {
            if (out.data().get(ToolOutput.SHAPE) instanceof Shape s
                    && report.evidence().stream().anyMatch(e -> e.id().equals(s.evidenceId()))) {
                shapes.add(s);
            }
            add(out.data().get(ToolOutput.SUPPORTING), Evidence.class, supporting);
            add(out.data().get(ToolOutput.CAUSES), Cause.class, causes);
        }
        return new ReviewInput(report, asked, ToolCall.fixed(filters), shapes, supporting, causes);
    }

    private static <T> void add(@Nullable Object from, Class<T> type, List<T> to) {
        if (from instanceof List<?> l) {
            l.stream().filter(type::isInstance).map(type::cast).forEach(to::add);
        }
    }
}

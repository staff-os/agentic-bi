package io.staffos.agent;

import io.staffos.agent.nlq.ConditionalQueries;
import io.staffos.agent.nlq.MultilingualQueries;
import io.staffos.agent.nlq.MultilingualQueries.Mode;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** 目录只提供候选，影子运行只记录固定结果码，不参与事件与执行。 */
final class LanguageRouting {
    private volatile Function<String, Mode> settings = tenant -> Mode.OFF;
    private volatile BiConsumer<String, String> observer = (mode, outcome) -> {};

    void configure(Function<String, Mode> modes) {
        settings = modes;
    }

    void observe(BiConsumer<String, String> sink) {
        observer = sink;
    }

    boolean eligible(String text, Scope scope) {
        return (MultilingualQueries.route(text) || ConditionalQueries.route(text))
                && settings.apply(scope.tenant()) != Mode.OFF;
    }

    @Nullable ParseOutcome parse(
            String text, SemanticModel model, Scope scope, Turn turn, QueryService queries) {
        var mode = settings.apply(scope.tenant());
        if (mode == Mode.OFF) {
            return null;
        }
        ParseOutcome reading;
        try {
            reading = null;
            if (turn.previous() == null && !turn.lost() && ConditionalQueries.route(text)) {
                reading = ConditionalQueries.parse(text, model, scope, turn, queries, mode);
            }
            if (reading == null) {
                reading = MultilingualQueries.parse(text, model, scope, turn, queries, mode);
            }
        } catch (RuntimeException unavailable) {
            record(mode, "UNAVAILABLE");
            return mode == Mode.ACTIVE
                    ? new ParseOutcome.Clarify(
                            "暂时无法完整核实指标、日期和条件，请限定数据集后重试。", "revise", text, List.of())
                    : null;
        }
        record(
                mode,
                reading == null
                        ? "UNSUPPORTED"
                        : reading instanceof ParseOutcome.Understood ? "BOUND" : "CLARIFY");
        return mode == Mode.ACTIVE ? reading : null;
    }

    private void record(Mode mode, String outcome) {
        try {
            observer.accept(mode.name(), outcome);
        } catch (RuntimeException ignored) {
            // 监控后端异常不改变本轮决策。
        }
    }
}

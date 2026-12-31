package io.staffos.agent;

import io.staffos.agent.DatasetPicker.Candidate;
import io.staffos.agent.DatasetPicker.Decision;
import io.staffos.agent.DatasetPicker.Status;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 按租户的模式使用自动选数据集的结果。影子模式只记录会选什么，回复不变。 */
public final class DatasetChoices {
    /** 点选数据集时，选项的种类。 */
    public static final String KIND = "dataset";

    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }

    /** 租户当前的模式，以及每次判断的去向。 */
    public interface Control {
        Mode mode(String tenant);

        /** 影子模式下系统选过数据又仍然反问，用户现在限定数据重问同一个问题。 */
        default boolean comparable(String sessionId, String question) {
            return false;
        }

        /**
         * 记录一次判断。
         *
         * @param chosen 用户指定的数据，系统判断时为空
         */
        void observe(SessionEvent reply, Mode mode, Decision decision, @Nullable String chosen);
    }

    /** 选用了哪份数据，以及可以换成哪几份。 */
    record Used(Candidate dataset, List<Candidate> others) {
        Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>(named(dataset));
            out.put("others", others.stream().map(Used::named).toList());
            return out;
        }

        private static Map<String, String> named(Candidate c) {
            return Map.of("key", c.key(), "name", c.name());
        }
    }

    /**
     * 对一个问题的处理。
     *
     * @param outcome 代替原解析的结果：直接回答，或请用户选择数据集；为空时保持原样
     * @param used 直接回答时用的数据
     * @param chosen 用户指定的数据，系统判断时为空
     */
    record Reply(
            Mode mode,
            Decision decision,
            @Nullable ParseOutcome outcome,
            @Nullable Used used,
            @Nullable String chosen) {}

    private final DatasetPicker picker;
    private final Control control;

    DatasetChoices(DatasetPicker picker, Control control) {
        this.picker = picker;
        this.control = control;
    }

    /** 启用大模型且模型已产出已编译结果或明确业务澄清时，跳过旧规则数据集选择器。 */
    static boolean settledByModel(boolean usesModel, ParseOutcome outcome) {
        return usesModel
                && (outcome instanceof ParseOutcome.Understood u && "model".equals(u.source())
                        || outcome instanceof ParseOutcome.Clarify c
                                && "revise".equals(c.kind())
                                && c.reason() != null);
    }

    /** 原解析需要反问，或者问题写明了数据集名称时才介入，其他情况返回 null。 */
    @Nullable Reply consider(
            String sessionId,
            String question,
            List<String> datasets,
            Turn turn,
            ParseOutcome parsed,
            SemanticModel model,
            Scope scope) {
        if (turn.choice() != null) {
            return null;
        }
        if (!datasets.isEmpty()) {
            return compared(sessionId, question, datasets, model, scope);
        }
        Mode mode = control.mode(scope.tenant());
        if (turn.previous() != null && !standalone(question, model, scope)) {
            return null;
        }
        boolean unclear = parsed instanceof ParseOutcome.Clarify;
        if (mode == Mode.OFF || !unclear && !picker.names(question, parsed, model, scope)) {
            return null;
        }
        Decision d = picker.decide(question, model, scope);
        if (mode == Mode.SHADOW || d.status() == Status.NONE) {
            return new Reply(mode, d, null, null, null);
        }
        if (d.status() == Status.INCOMPLETE) {
            return new Reply(
                    mode,
                    d,
                    new ParseOutcome.Clarify(
                            "无法核对全部候选，请先限定数据集或补充完整指标名称。", "append", question, List.of()),
                    null,
                    null);
        }
        List<Candidate> able = d.able();
        if (d.status() == Status.PICKED) {
            Candidate only = able.getFirst();
            return new Reply(mode, d, only.answer(), new Used(only, others(d, only.key())), null);
        }
        if (!unclear) {
            return new Reply(mode, d, null, null, null);
        }
        var options =
                able.stream().map(c -> new ParseOutcome.Clarify.Option(c.name(), c.key())).toList();
        return new Reply(
                mode,
                d,
                new ParseOutcome.Clarify("这几份数据都能回答，你想用哪一份？", KIND, question, options),
                null,
                null);
    }

    /**
     * 影子模式：用户限定一份数据重问同一个问题时再判断一次，核对系统会不会选同一份。回复不变。
     *
     * <p>不要求这次得到回答。系统选错时，用户要的那份往往正是规则答不了的，只比较答出来的会高估一致率。
     */
    private @Nullable Reply compared(
            String sessionId,
            String question,
            List<String> datasets,
            SemanticModel model,
            Scope scope) {
        if (datasets.size() != 1
                || control.mode(scope.tenant()) != Mode.SHADOW
                || !control.comparable(sessionId, question)) {
            return null;
        }
        Decision d = picker.decide(question, model, scope);
        return new Reply(Mode.SHADOW, d, null, null, datasets.getFirst());
    }

    /** 会话里已有回答时，只处理自己说了指标的新问题，追问仍沿用上一轮的数据。 */
    private static boolean standalone(String question, SemanticModel model, Scope scope) {
        return !RuleBasedQuestionParser.wordedAsFollowUp(question)
                && new SemanticSearch()
                        .mentions(model, question, scope).stream()
                                .anyMatch(h -> h.kind() == SemanticSearch.Kind.METRIC);
    }

    /** 用户点选了一份数据。回答不了时返回 null，按限定这份数据处理。 */
    @Nullable Reply chosen(String question, String dataset, SemanticModel model, Scope scope) {
        var answer = picker.within(question, dataset, model, scope);
        if (answer == null) {
            return null;
        }
        Decision d = picker.decide(question, model, scope);
        String name = model.dataset(dataset).orElseThrow().name();
        var used = new Used(new Candidate(dataset, name, 0, answer), others(d, dataset));
        return new Reply(control.mode(scope.tenant()), d, answer, used, dataset);
    }

    private static List<Candidate> others(Decision d, String key) {
        return d.able().stream().filter(c -> !c.key().equals(key)).toList();
    }

    void observe(SessionEvent reply, Reply r) {
        control.observe(reply, r.mode(), r.decision(), r.chosen());
    }
}

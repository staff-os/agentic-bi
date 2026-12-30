package io.staffos.agent;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.Lineage;
import io.staffos.query.time.Today;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** 只从本会话的有序事件重建编辑起点，不单独缓存上一次的查询或业务结果。 */
record EditHistory(
        @Nullable SessionEvent last,
        @Nullable SessionEvent pending,
        boolean directlyAfterAnswer,
        Map<Integer, SessionEvent> turns,
        Map<Long, SessionEvent> answers) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    // 只收到普通对话回复时，跨语言分组编辑尚未完成。改时间不能跳过本轮并复用旧总计。
    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final java.util.regex.Pattern GROUP_EDIT =
            java.util.regex.Pattern.compile(
                    "(?iu)^(?:"
                            + QUERY.words("request.polite")
                            + " *)?"
                            + QUERY.words("group.edit")
                            + " +\\S.*$");

    private static boolean unfinishedEdit(SessionEvent message) {
        var text = message.payload().get("text");
        return EditRanking.looksLike(text)
                || text instanceof String s
                        && GROUP_EDIT.matcher(Vocabulary.normalize(s)).matches();
    }

    static EditHistory before(List<SessionEvent> log, long current) {
        int turn = 0;
        long user = 0;
        SessionEvent last = null;
        SessionEvent pending = null;
        SessionEvent unfinished = null;
        Map<Integer, SessionEvent> turns = new HashMap<>();
        Map<Long, SessionEvent> answers = new HashMap<>();
        for (var e : log) {
            if (e.seq() >= current) {
                break;
            }
            var body = e.payload();
            switch (e.type()) {
                case EventType.USER_MESSAGE -> {
                    if (unfinished != null) {
                        pending = unfinished;
                    }
                    unfinished = e;
                    user = e.seq();
                    turn++;
                    if (Boolean.TRUE.equals(body.get("fresh"))) {
                        last = null;
                        pending = null;
                    }
                }
                case EventType.ANSWER -> {
                    if ("ontology".equals(body.get("source"))) {
                        unfinished = null;
                        last = null;
                        pending = null;
                        turns.clear();
                        answers.clear();
                        continue;
                    }
                    if (body.get("replyTo") instanceof Number seq
                            && (seq.longValue() != user || turns.containsKey(turn))) {
                        continue;
                    }
                    unfinished = null;
                    last = e;
                    pending = null;
                    turns.put(turn, e);
                    answers.put(e.seq(), e);
                }
                case EventType.ERROR, EventType.CLARIFICATION, EventType.OUT_OF_SCOPE -> {
                    unfinished = null;
                    pending = e;
                }
                case EventType.DIALOGUE -> {
                    if (unfinished != null && unfinishedEdit(unfinished)) {
                        pending = unfinished;
                    }
                    unfinished = null;
                    if (last != null
                            && body.get("editCancelledFrom") instanceof Number seq
                            && seq.longValue() == last.seq()) {
                        pending = null;
                    } else if (changesTopic(last, body)) {
                        last = null;
                        pending = null;
                    }
                }
                case EventType.BUSINESS_CHOICE, EventType.BUSINESS_PREVIEW -> {
                    unfinished = null;
                    last = null;
                    pending = null;
                    turns.clear();
                    answers.clear();
                }
                case EventType.GOAL_PROGRESS, EventType.PLAN_PROPOSED, EventType.REPORT -> {
                    unfinished = null;
                    last = null;
                    pending = null;
                }
                default -> {
                    // 诊断、进度和反馈均不能修改成功链。
                }
            }
        }
        // 只有提问或意图、没有结果的半轮也必须确认。不能因服务重启而默认用户放弃了这次修改。
        if (unfinished != null) {
            pending = unfinished;
        }
        return new EditHistory(
                last, pending, turns.get(turn - 1) == last, Map.copyOf(turns), Map.copyOf(answers));
    }

    static EditHistory before(SessionEventStore events, SessionEvent user) {
        return before(events.after(user.sessionId(), 0), user.seq());
    }

    /** 同一指标的口径解释可继续原查询，切换目录焦点则不能复用另一份数据的条件。 */
    private static boolean changesTopic(@Nullable SessionEvent last, Map<String, Object> body) {
        if (last == null || !body.containsKey("metric") && !body.containsKey("dataset")) {
            return false;
        }
        var metrics = JSON.valueToTree(last.payload().get("query")).path("metrics");
        return metrics.size() != 1
                || !metrics.path(0).path("metric").asString("").equals(body.get("metric"));
    }

    long source() {
        return last == null ? 0 : last.seq();
    }

    @Nullable SessionEvent previous(int restore, boolean undo) {
        if (restore > 0) {
            return turns.get(restore);
        }
        if (!undo) {
            return last;
        }
        if (last == null
                || !(last.payload().get("editedFrom") instanceof Number seq)
                || seq.longValue() >= last.seq()) {
            return null;
        }
        return answers.get(seq.longValue());
    }

    boolean reusable(QueryService queries, Scope scope, List<String> datasets) {
        if (last == null) {
            return false;
        }
        var node = JSON.valueToTree(last.payload().get("result")).path("lineage");
        if (!node.isObject()) {
            return false;
        }
        var lineage = JSON.treeToValue(node, Lineage.class);
        if (lineage.unverified()
                || !queries.mayReplay(lineage, scope)
                || !datasets.isEmpty() && !datasets.containsAll(lineage.datasets())) {
            return false;
        }
        // 实体核实、同义词和限定目录都会产生临时模型。版本必须来自实际执行仓库，不能从解析副本推断。
        try {
            var original = queries.parser().parse(JSON.valueToTree(effectiveQuery(last)));
            var bound = queries.compile(original, scope);
            return bound.modelVersion() == lineage.modelVersion()
                    && bound.aclFingerprint().equals(lineage.aclFingerprint())
                    && bound.calibers().equals(lineage.calibers())
                    && bound.datasets().equals(lineage.datasets());
        } catch (io.staffos.common.BiException rejected) {
            return false;
        }
    }

    static Object effectiveQuery(SessionEvent answer) {
        return answer.payload().getOrDefault("effectiveQuery", answer.payload().get("query"));
    }

    /** 对话跨日或跨月后，“按地区拆开”仍拆分原数字。另存的分析和看板继续使用相对周期。 */
    static @Nullable QuestionFrame context(SessionEvent answer, Today clock) {
        var frame = QuestionFrame.fromMap(answer.payload().get("frame"));
        if (frame == null || frame.range() == null || "all_records".equals(frame.range())) {
            return frame;
        }
        var raw =
                JSON.valueToTree(answer.payload().get("result"))
                        .path("lineage")
                        .path("resolvedTime");
        if (!raw.isObject()) {
            return frame;
        }
        var actual = JSON.treeToValue(raw, io.staffos.query.time.ResolvedTime.class);
        var now = clock.period(frame.asked());
        return actual.start().equals(now.start()) && actual.end().equals(now.end())
                ? frame
                : frame.withPeriod(TimeRange.absolute(actual.start(), actual.end()));
    }

    private static final java.util.Set<String> SUPERSEDING_EVENTS =
            java.util.Set.of(EventType.USER_MESSAGE, EventType.ANSWER, EventType.TURN_DONE);

    static boolean current(SessionEventStore events, SessionEvent user) {
        return !Thread.currentThread().isInterrupted()
                && !events.hasAnyTypeAfter(user.sessionId(), user.seq(), SUPERSEDING_EVENTS);
    }
}

package io.staffos.app.intelligence;

import io.staffos.agent.AgentService;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.memory.AnswerFeedbackStore;
import io.staffos.app.intelligence.GapLedger.Signal;
import io.staffos.app.intelligence.HintGovernance.DraftRequest;
import io.staffos.app.intelligence.HintGovernance.Edit;
import io.staffos.app.intelligence.HintGovernance.Target;
import io.staffos.app.intelligence.HintGovernance.Workspace;
import io.staffos.app.intelligence.HintStore.Proposal;
import io.staffos.app.intelligence.HintStore.State;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Hint;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 把可观察行为聚合成候选。只使用明确授权的短语，不把自由文本、点击或差评当成指标定义。 */
@Service
public class LearningService {
    private static final Vocabulary LEXICON = Vocabulary.of("governance");

    public record CorrectionInput(String phrase, String metric, boolean consent) {}

    public record CorrectionForm(List<Target> metrics, boolean submitted) {}

    public record GapItem(
            String id,
            String category,
            String state,
            int sessions,
            int clarifications,
            int complaints,
            int corrections,
            String phrase,
            String metric,
            String metricName,
            String explanation,
            @Nullable Edit suggestion,
            String proposalId) {}

    public record Gaps(long base, int windowDays, boolean truncated, List<GapItem> items) {}

    public record AcceptGap(long base) {}

    private record Source(String question, Set<String> limits, Set<String> answered) {}

    private record Group(GapItem item, List<Signal> signals) {}

    private static final Pattern TERM = Pattern.compile("[\\p{IsHan}]{2,16}");
    private static final Pattern UNSAFE = Pattern.compile(LEXICON.alternatives("feedback.private"));
    private final AgentService agent;
    private final SessionEventStore events;
    private final AnswerFeedbackStore feedback;
    private final GapLedger ledger;
    private final HintGovernance governance;
    private final HintStore store;
    private final JdbcClient jdbc;
    private final JsonMapper json;

    public LearningService(
            AgentService agent,
            SessionEventStore events,
            AnswerFeedbackStore feedback,
            GapLedger ledger,
            HintGovernance governance,
            HintStore store,
            JdbcClient jdbc,
            JsonMapper json) {
        this.agent = agent;
        this.events = events;
        this.feedback = feedback;
        this.ledger = ledger;
        this.governance = governance;
        this.store = store;
        this.jdbc = jdbc;
        this.json = json;
    }

    private void owned(Scope scope, String id) {
        try {
            agent.session(id, scope);
        } catch (BiException ex) {
            if (ex.code() == ErrorCode.PERMISSION_DENIED || ex.code() == ErrorCode.NOT_FOUND) {
                throw HintStore.missing();
            }
            throw ex;
        }
    }

    private Source source(Scope scope, String id, long seq) {
        owned(scope, id);
        SessionEvent user = null;
        for (var e : events.after(id, 0)) {
            if (e.seq() > seq) {
                break;
            }
            if (EventType.USER_MESSAGE.equals(e.type())) {
                user = e;
            }
            if (e.seq() != seq || user == null) {
                continue;
            }
            var answered = new HashSet<String>();
            if (EventType.ANSWER.equals(e.type())) {
                feedback.find(id, seq)
                        .filter(f ->
                                scope.tenant().equals(f.tenant())
                                        && scope.userId().equals(f.owner())
                                        && "down".equals(f.rating())
                                        && "metric".equals(f.reason()))
                        .orElseThrow(HintStore::missing);
                json.valueToTree(e.payload())
                        .path("query")
                        .path("metrics")
                        .forEach(m -> answered.add(m.path("metric").asString("")));
            } else if (!EventType.CLARIFICATION.equals(e.type())) {
                throw HintStore.missing();
            }
            Set<String> limits = new HashSet<>();
            json.valueToTree(user.payload())
                    .path("datasets")
                    .forEach(d -> limits.add(d.path("key").asString("")));
            return new Source(Objects.toString(user.payload().get("text"), ""), limits, answered);
        }
        throw HintStore.missing();
    }

    private List<Target> choices(Scope scope, Source source) {
        var model = governance.catalog(scope).model();
        return model.metrics().stream()
                .filter(m -> !source.answered().contains(m.key()))
                .filter(m ->
                        source.limits().isEmpty()
                                || source.limits().containsAll(model.datasetsOf(m.key())))
                .filter(m ->
                        HintGovernance.unit(m) != null && SemanticSearch.queryable(model, m, scope))
                .map(m -> Target.of(m, model))
                .toList();
    }

    public CorrectionForm form(Scope scope, String id, long seq) {
        var metrics = choices(scope, source(scope, id, seq));
        boolean existing =
                jdbc.sql(
                                        "SELECT COUNT(*) FROM learning_signal WHERE tenant=? AND"
                                                + " session_id=? AND seq=? AND origin='CORRECTION'")
                                .params(scope.tenant(), id, seq)
                                .query(Long.class)
                                .single()
                        > 0;
        return new CorrectionForm(metrics, existing);
    }

    @Transactional
    public void correct(Scope scope, String id, long seq, CorrectionInput input) {
        var source = source(scope, id, seq);
        String word = Hint.normalize(Objects.toString(input.phrase(), ""));
        if (!input.consent()
                || !TERM.matcher(word).matches()
                || UNSAFE.matcher(word).find()
                || !Hint.normalize(source.question()).contains(word)) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "请确认授权，并填写原问题中的 2–16 个汉字业务短语，不含个人信息、时间或条件");
        }
        var metric =
                choices(scope, source).stream()
                        .filter(m -> m.key().equals(input.metric()))
                        .findFirst()
                        .orElseThrow(HintStore::missing);
        ledger.correct(scope, id, seq, source.question(), word, metric.key(), metric.caliber());
    }

    public void withdraw(Scope scope, String id, long seq) {
        owned(scope, id);
        ledger.withdraw(scope, id, seq);
    }

    public Gaps gaps(Scope scope) {
        var w = governance.workspace(scope);
        var all = ledger.recent(scope.tenant());
        return new Gaps(
                w.version(),
                90,
                all.size() > 5000,
                groups(scope, w, all).stream()
                        .map(Group::item)
                        .sorted(
                                java.util.Comparator.comparing(
                                                (GapItem x) -> !x.state().equals("READY"))
                                        .thenComparing(
                                                java.util.Comparator.comparingInt(GapItem::sessions)
                                                        .reversed()))
                        .limit(100)
                        .toList());
    }

    private List<Group> groups(Scope scope, Workspace w, List<Signal> all) {
        List<Group> groups = new ArrayList<>();
        var topics =
                all.stream()
                        .limit(5000)
                        .collect(
                                Collectors.groupingBy(
                                        Signal::topic, LinkedHashMap::new, Collectors.toList()));
        var conflicts =
                all.stream()
                        .filter(s -> s.origin().equals("CORRECTION"))
                        .collect(
                                Collectors.groupingBy(
                                        Signal::phrase,
                                        Collectors.mapping(Signal::metric, Collectors.toSet())));
        for (var list : topics.values()) {
            var item = diagnose(scope, w, list, conflicts);
            if (item != null) {
                groups.add(new Group(item, list));
            }
        }
        return groups;
    }

    private static int sessions(List<Signal> list, String origin) {
        return (int)
                list.stream()
                        .filter(s -> origin.equals(s.origin()))
                        .map(Signal::session)
                        .distinct()
                        .count();
    }

    private static boolean linkedRating(List<Signal> list, List<Signal> corrections) {
        var bad =
                list.stream()
                        .filter(s -> s.origin().equals("RATING") && s.reason().equals("metric"))
                        .map(s -> s.session() + ":" + s.seq())
                        .collect(Collectors.toSet());
        return corrections.stream().anyMatch(s -> bad.contains(s.session() + ":" + s.seq()));
    }

    private static @Nullable GapItem diagnostic(
            String id, int n, int repeat, int down, List<Signal> list) {
        if (repeat < 2 && down == 0 && sessions(list, "ERROR") == 0) {
            return null;
        }
        String reason =
                list.stream()
                        .filter(e -> !e.origin().equals("CLARIFY"))
                        .map(Signal::reason)
                        .findFirst()
                        .orElse("repeat");
        String message =
                switch (reason) {
                    case "repeat" -> "同类问法在多个会话中需要澄清，尚未收到明确的指标纠正";
                    case "metric" -> "用户反馈指标不符，等待用户明确短语和正确指标";
                    case "filter", "time", "grain" -> "请核对筛选、时间和分组，不能用新增别名修正";
                    case "number", "execution" -> "请核对数据质量、刷新情况和取数服务";
                    case "permission" -> "请检查访问授权，不生成指标变更";
                    case "missing" -> "请核查目录是否缺少指标或字段";
                    default -> "需人工核实原因";
                };
        return new GapItem(
                id, reason, "OBSERVE", n, repeat, down, 0, "", "", "", message, null, "");
    }

    private @Nullable GapItem diagnose(
            Scope scope, Workspace w, List<Signal> list, Map<String, Set<String>> conflicts) {
        int n = (int) list.stream().map(Signal::session).distinct().count();
        int repeat = sessions(list, "CLARIFY");
        int down = sessions(list, "RATING");
        var corrections = list.stream().filter(s -> s.origin().equals("CORRECTION")).toList();
        String id =
                Hashing.sha256(scope.tenant() + "|" + w.version() + "|" + GapLedger.digest(list));
        if (corrections.isEmpty()) {
            return diagnostic(id, n, repeat, down, list);
        }
        var c = corrections.getFirst();
        var target =
                w.metrics().stream()
                        .filter(m -> m.key().equals(c.metric()) && m.caliber().equals(c.caliber()))
                        .findFirst();
        if (target.isEmpty()
                || corrections.stream()
                        .anyMatch(e ->
                                w.metrics().stream()
                                        .noneMatch(m ->
                                                m.key().equals(e.metric())
                                                        && m.caliber().equals(e.caliber())))) {
            return null;
        }
        var label = target.get();
        boolean conflict =
                conflicts.get(c.phrase()).size() > 1
                        || corrections.stream()
                                .anyMatch(e ->
                                        !e.phrase().equals(c.phrase())
                                                || !e.metric().equals(c.metric()));
        boolean linked = linkedRating(list, corrections);
        boolean known =
                w.active().concepts().stream()
                        .anyMatch(x ->
                                x.enabled()
                                        && x.phrases().stream()
                                                .map(Hint::normalize)
                                                .anyMatch(c.phrase()::equals));
        String state =
                conflict
                        ? "CONFLICT"
                        : known ? "KNOWN" : linked || repeat >= 2 ? "READY" : "OBSERVE";
        String message =
                switch (state) {
                    case "CONFLICT" -> "同一问法的纠正意见冲突，需要先核准业务含义";
                    case "KNOWN" -> "已有同名短语，请在概念目录复核定义，避免重复发布";
                    case "READY" -> linked ? "指标差评与明确纠正一致，可核实后转为草稿" : "重复澄清且收到明确纠正，可核实后转为草稿";
                    default -> "已收到纠正，等待另一个会话中的同类澄清";
                };
        String proposal = "";
        if (state.equals("READY")) {
            var pending = existing(scope, w, list);
            if (pending != null) {
                proposal = pending.id();
                state = pending.state() == State.REJECTED ? "REJECTED" : "PROPOSED";
                message = state.equals("REJECTED") ? "本批提案已驳回，等待新证据" : "已转入提案审批，新增信号保留至下一轮";
            }
        }
        return new GapItem(
                id,
                "meaning",
                state,
                n,
                repeat,
                down,
                corrections.size(),
                c.phrase(),
                label.key(),
                label.name(),
                message,
                state.equals("READY") ? suggestion(c, label, n) : null,
                proposal);
    }

    private @Nullable Proposal existing(Scope scope, Workspace w, List<Signal> events) {
        for (var b : ledger.batches(scope.tenant(), events.getFirst().topic())) {
            if (b.base() != w.version()) {
                continue;
            }
            var frozen = events.stream().filter(s -> s.id() <= b.through()).toList();
            if (!b.digest().equals(GapLedger.digest(frozen))) {
                continue;
            }
            var proposal = store.get(scope.tenant(), b.proposal());
            if (proposal.state() != State.REJECTED || events.size() == frozen.size()) {
                return proposal;
            }
        }
        return null;
    }

    private static Edit suggestion(Signal c, Target target, int count) {
        String term = c.phrase();
        String negative = term + ("CNY".equals(target.unit()) ? "件数" : "金额");
        return new Edit(
                "",
                term,
                target.key(),
                "按" + target.name() + "的当前口径统计（" + target.unit() + "）",
                "用户授权纠正，涉及 " + count + " 个会话",
                List.of(term),
                List.of("上周" + term, "昨天" + term),
                List.of("上周" + negative),
                true);
    }

    /** 只接收当前服务端候选，客户端不能指定词义或越过 P1 直接发布。 */
    @Transactional
    public Proposal accept(Scope scope, String gap, AcceptGap request) {
        if (!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅数据管理员可处理知识缺口");
        }
        jdbc.sql("SELECT revision FROM semantic_snapshot WHERE id=1 FOR UPDATE")
                .query(Long.class)
                .single();
        var w = governance.workspace(scope);
        if (w.version() != request.base()) {
            throw HintStore.conflict();
        }
        var group =
                groups(scope, w, ledger.recent(scope.tenant())).stream()
                        .filter(g -> g.item().id().equals(gap))
                        .findFirst()
                        .orElseThrow(HintStore::conflict);
        var item = group.item();
        if ("PROPOSED".equals(item.state())) {
            return governance.detail(scope, item.proposalId());
        }
        if (item.suggestion() == null) {
            throw HintStore.conflict();
        }
        var p =
                governance.save(
                        scope,
                        null,
                        new DraftRequest(
                                "gap-" + gap.substring(0, 40), w.version(), 0, item.suggestion()));
        ledger.freeze(scope.tenant(), p, group.signals().getFirst().topic(), group.signals());
        return p;
    }
}

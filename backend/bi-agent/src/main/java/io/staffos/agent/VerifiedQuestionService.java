package io.staffos.agent;

import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.AnswerFeedbackStore;
import io.staffos.agent.nlq.Alternatives;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.SemanticModelLoader;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Turns a down-rated answer into a verified question. A steward writes the question the way it
 * should have been understood, sees what it computes, and publishes that reading for the corrected
 * words, for the words that were asked, or both.
 *
 * <p>Entries live in the semantic model, so they reach every instance, survive a restart and go to
 * review with the metrics they use. They belong to the steward's tenant. Only the reading is kept:
 * whoever asks is answered with their own permissions.
 */
public final class VerifiedQuestionService {
    /** Entries in use or waiting for review that one tenant may add. */
    public static final int MAX_PER_TENANT = 500;

    /** The words the steward wrote. */
    public static final String CORRECTED = "corrected";

    /** The words the user asked. */
    public static final String ORIGINAL = "original";

    private final SemanticRepository semantics;
    private final QueryService queries;
    private final QuestionParser parser;
    private final IntentRouter router;
    private final AnswerFeedbackStore feedback;
    private final SessionEventStore events;
    private final Clock clock;
    private final RuleBasedQuestionParser rules;
    private final Alternatives alternatives;
    private final JsonMapper json = JsonMapper.builder().build();

    public VerifiedQuestionService(
            SemanticRepository semantics,
            QueryService queries,
            QuestionParser parser,
            IntentRouter router,
            AnswerFeedbackStore feedback,
            SessionEventStore events,
            Clock clock) {
        this.semantics = semantics;
        this.queries = queries;
        this.rules = new RuleBasedQuestionParser(queries);
        this.alternatives = new Alternatives(rules);
        this.parser = parser;
        this.router = router;
        this.feedback = feedback;
        this.events = events;
        this.clock = clock;
    }

    /**
     * An entry as stewards see it.
     *
     * @param id id
     * @param question the words that hit it
     * @param status in use, waiting for review or disabled
     * @param metrics names of the metrics it uses
     * @param shared true for entries of the deployed catalog, which are read-only here
     * @param verifiedBy who last checked it
     * @param lastVerified when; null for the deployed catalog
     */
    public record VerifiedQuestion(
            String id,
            String question,
            VerifiedQueryStatus status,
            List<String> metrics,
            boolean shared,
            String verifiedBy,
            @Nullable Instant lastVerified) {}

    /**
     * Words that could be published.
     *
     * @param kind {@link #CORRECTED} or {@link #ORIGINAL}
     * @param text the words
     * @param problem why they cannot be published; null when they can
     */
    public record VerifiedWording(String kind, String text, @Nullable String problem) {}

    /**
     * What a question computes for the steward.
     *
     * @param question the question
     * @param query how it is understood, as semq/v1 JSON; sent back unchanged to publish it
     * @param conditions the understanding in words
     * @param notes parts of the query to look at because the conditions do not show them
     * @param engine what parsed it; null for an existing entry
     * @param result the result with the steward's permissions
     * @param modelVersion semantic model it was computed with; publishing under another is refused
     * @param wordings words that can be published; empty for an existing entry
     */
    public record VerifiedTrial(
            String question,
            String query,
            List<String> conditions,
            List<String> notes,
            @Nullable String engine,
            QueryResult result,
            long modelVersion,
            List<VerifiedWording> wordings) {}

    /**
     * A checked trial to publish.
     *
     * @param question the corrected question
     * @param query the query the trial returned
     * @param modelVersion the model version the trial returned
     * @param wordings which words to publish: {@link #CORRECTED}, {@link #ORIGINAL} or both
     */
    public record VerifiedDraft(
            String question, String query, long modelVersion, List<String> wordings) {}

    /** A query that compiles, with the canonical keys of what it uses. */
    private record Bound(
            SemanticQuery query, String text, List<String> metrics, List<String> dimensions) {}

    // ------------------------------------------------------------------ list

    /** The tenant's own entries, latest first, then the shared ones. */
    public List<VerifiedQuestion> list(Scope scope) {
        requireSteward(scope);
        SemanticModel model = semantics.current(scope);
        return model.verifiedQueries(scope.tenant()).stream()
                .filter(q -> visible(q, model, scope))
                .sorted(
                        Comparator.comparing((VerifiedQuery q) -> q.tenant() == null)
                                .thenComparing(
                                        VerifiedQuery::lastVerified, Comparator.reverseOrder())
                                .thenComparing(VerifiedQuery::id))
                .map(q -> view(q, model))
                .toList();
    }

    // ------------------------------------------------------------------ from feedback

    /** Understands and computes a corrected question; nothing is saved. */
    public VerifiedTrial preview(Scope scope, String sessionId, long seq, String corrected) {
        requireSteward(scope);
        AnswerFeedback complaint = complaint(scope, sessionId, seq);
        String question = words(corrected);
        if (router.route(question) != Intent.QUERY) {
            throw invalid("归因和周报类问题由分析计划处理，不能设为已验证问句，请改成查询指标的问句");
        }
        SemanticModel model = semantics.current(scope);
        ParseOutcome outcome = parser.parse(question, model, scope, Turn.NEW, "", false);
        if (outcome instanceof ParseOutcome.Clarify c) {
            String options =
                    c.options().stream()
                            .map(ParseOutcome.Clarify.Option::label)
                            .reduce((a, b) -> a + "、" + b)
                            .map(s -> "（" + s + "）")
                            .orElse("");
            throw invalid("问句还不够明确：" + c.question() + options);
        }
        ParseOutcome.Understood u = (ParseOutcome.Understood) outcome;
        Bound bound = bind(write(u.query()), model, scope, u.frame());
        List<VerifiedWording> wordings = new ArrayList<>();
        texts(complaint, question)
                .forEach((kind, text) -> {
                    String problem =
                            ORIGINAL.equals(kind) && neededContext(complaint)
                                    ? "这句是追问，或原会话已删除，离开上文后含义不完整"
                                    : problem(
                                            entry(Ids.newId("vq"), text, bound, scope),
                                            model,
                                            scope);
                    wordings.add(new VerifiedWording(kind, text, problem));
                });
        return trial(question, bound, model, scope, u.engine(), wordings);
    }

    /** Publishes a checked trial for the chosen words; all of them or none. */
    public List<VerifiedQuestion> publish(
            Scope scope, String sessionId, long seq, VerifiedDraft draft) {
        requireSteward(scope);
        AnswerFeedback complaint = complaint(scope, sessionId, seq);
        Map<String, String> texts = texts(complaint, words(draft.question()));
        if (draft.wordings().isEmpty() || !texts.keySet().containsAll(draft.wordings())) {
            throw invalid("请选择要发布的问句");
        }
        if (draft.wordings().contains(ORIGINAL) && neededContext(complaint)) {
            throw invalid("原问句是追问，或原会话已删除，不能单独发布");
        }
        List<String> ids = new ArrayList<>();
        SemanticModel next =
                semantics.update(b -> {
                    SemanticModel model = unchanged(draft.modelVersion(), scope);
                    Bound bound = bind(draft.query(), model, scope, null);
                    for (String kind : new java.util.LinkedHashSet<>(draft.wordings())) {
                        String text = texts.get(kind);
                        String hash =
                                SemanticModelLoader.questionHash(
                                        java.util.Objects.requireNonNull(text));
                        // 停用过的同一问句沿用原编号，避免停用记录越积越多。
                        String id =
                                model.verifiedQueries(scope.tenant()).stream()
                                        .filter(q -> q.disabled() && q.tenant() != null)
                                        .filter(q -> q.questionHash().equals(hash))
                                        .map(VerifiedQuery::id)
                                        .findFirst()
                                        .orElseGet(() -> Ids.newId("vq"));
                        VerifiedQuery entry = entry(id, text, bound, scope);
                        requireNew(entry, model, scope);
                        String problem = problem(entry, model, scope);
                        if (problem != null) {
                            throw invalid("「" + text + "」不能发布：" + problem);
                        }
                        b.putVerifiedQuery(entry);
                        ids.add(id);
                    }
                    requireRoom(model, scope, ids.size());
                    return b;
                });
        return ids.stream().map(id -> view(next.verifiedQuery(id).orElseThrow(), next)).toList();
    }

    // ------------------------------------------------------------------ existing entries

    /** Computes an existing entry under the current calibers, to decide whether it still holds. */
    public VerifiedTrial review(Scope scope, String id) {
        requireSteward(scope);
        SemanticModel model = semantics.current(scope);
        VerifiedQuery q = own(id, model, scope);
        return trial(
                q.question(), bind(q.query(), model, scope, null), model, scope, null, List.of());
    }

    /** Puts an entry that waits for review, or was disabled, back in use. */
    public VerifiedQuestion confirm(Scope scope, String id, long modelVersion) {
        requireSteward(scope);
        return change(
                id,
                scope,
                (q, model) -> {
                    if (q.status() == VerifiedQueryStatus.ACTIVE) {
                        throw new BiException(ErrorCode.CONFLICT, "这条问句已经生效");
                    }
                    unchanged(modelVersion, scope);
                    bind(q.query(), model, scope, null);
                    requireNew(q, model, scope);
                    if (q.disabled()) {
                        requireRoom(model, scope, 1);
                    }
                    return q.confirmed(scope.userId(), clock.instant());
                });
    }

    /** Takes an entry out of use; the question is then parsed like any other. */
    public VerifiedQuestion disable(Scope scope, String id) {
        requireSteward(scope);
        return change(id, scope, (q, model) -> q.withStatus(VerifiedQueryStatus.DISABLED));
    }

    private VerifiedQuestion change(
            String id,
            Scope scope,
            java.util.function.BiFunction<VerifiedQuery, SemanticModel, VerifiedQuery> to) {
        SemanticModel next =
                semantics.update(b -> {
                    SemanticModel model = semantics.current(scope);
                    return b.putVerifiedQuery(to.apply(own(id, model, scope), model));
                });
        return view(next.verifiedQuery(id).orElseThrow(), next);
    }

    // ------------------------------------------------------------------ checks

    private AnswerFeedback complaint(Scope scope, String sessionId, long seq) {
        return feedback.find(sessionId, seq)
                .filter(f -> f.tenant().equals(scope.tenant()) && "down".equals(f.rating()))
                .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "差评不存在，或提问人已撤回"));
    }

    /** The words that may be published, by kind; the asked ones only when they differ. */
    private static Map<String, String> texts(AnswerFeedback complaint, String corrected) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put(CORRECTED, corrected);
        String asked = complaint.question().strip();
        if (!asked.isEmpty()
                && !SemanticModelLoader.questionHash(asked)
                        .equals(SemanticModelLoader.questionHash(corrected))) {
            out.put(ORIGINAL, asked);
        }
        return out;
    }

    /** Whether the rated answer relied on the one before it; assumed when the session is gone. */
    private boolean neededContext(AnswerFeedback f) {
        for (SessionEvent e : events.after(f.sessionId(), f.seq() - 1)) {
            if (e.seq() == f.seq()) {
                return e.payload().get("followUp") != null;
            }
        }
        return true;
    }

    /** Why asking these words would not reach the entry; null when it would. */
    private @Nullable String problem(VerifiedQuery entry, SemanticModel model, Scope scope) {
        String text = entry.question();
        if (text.length() > QuestionService.MAX_QUESTION) {
            return "超过 " + QuestionService.MAX_QUESTION + " 字";
        }
        if (same(entry, model, scope) != null) {
            return "已有相同的已验证问句";
        }
        if (router.route(text) != Intent.QUERY) {
            return "会进入归因或周报流程，不使用已验证问句";
        }
        if (RuleBasedQuestionParser.wordedAsFollowUp(text)) {
            return "带有追问用词，提问时会沿用上文";
        }
        SemanticModel trial = model.toBuilder().putVerifiedQuery(entry).build();
        if (rules.parse(text, trial, scope) instanceof ParseOutcome.Understood u
                && u.source().equals("verified:" + entry.id())) {
            return null;
        }
        return "含有多义词，系统会先请提问人选择";
    }

    /** Another entry in use, or waiting for review, that the same words would hit. */
    private static @Nullable VerifiedQuery same(
            VerifiedQuery entry, SemanticModel model, Scope scope) {
        return model.verifiedQueries(scope.tenant()).stream()
                .filter(q -> !q.disabled() && !q.id().equals(entry.id()))
                .filter(q -> q.questionHash().equals(entry.questionHash()))
                .findFirst()
                .orElse(null);
    }

    private static void requireNew(VerifiedQuery entry, SemanticModel model, Scope scope) {
        if (same(entry, model, scope) != null) {
            throw new BiException(ErrorCode.CONFLICT, "已有相同的已验证问句「" + entry.question() + "」");
        }
    }

    private static void requireRoom(SemanticModel model, Scope scope, int more) {
        long used =
                model.verifiedQueries(scope.tenant()).stream()
                        .filter(q -> q.tenant() != null && !q.disabled())
                        .count();
        if (used + more > MAX_PER_TENANT) {
            throw invalid("已验证问句最多 " + MAX_PER_TENANT + " 条，请先停用不再需要的问句");
        }
    }

    /** The current model, when it is still the one the steward saw results of. */
    private SemanticModel unchanged(long version, Scope scope) {
        SemanticModel model = semantics.current(scope);
        if (model.version() != version) {
            throw new BiException(ErrorCode.CONFLICT, "语义模型已更新，请重新试算后再确认");
        }
        return model;
    }

    private static VerifiedQuery own(String id, SemanticModel model, Scope scope) {
        VerifiedQuery q =
                model.verifiedQuery(id)
                        .filter(x -> x.visibleTo(scope.tenant()) && visible(x, model, scope))
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "已验证问句不存在"));
        if (q.tenant() == null) {
            throw new BiException(ErrorCode.CONFLICT, "内置问句由部署配置维护，所有租户共用，不能在这里修改");
        }
        return q;
    }

    /** Metrics that no longer exist do not hide an entry, so that it can still be disabled. */
    private static boolean visible(VerifiedQuery q, SemanticModel model, Scope scope) {
        return q.metrics().stream()
                .allMatch(k ->
                        model.metric(k)
                                .map(m -> SemanticSearch.visible(model, m.domain(), scope))
                                .orElse(true));
    }

    // ------------------------------------------------------------------ queries

    private Bound bind(
            String text, SemanticModel model, Scope scope, @Nullable QuestionFrame frame) {
        SemanticQuery query = queries.parser().parse(text);
        CompiledQuery compiled;
        try {
            compiled = queries.compile(query, model, scope);
        } catch (BiException e) {
            if (e.code() != ErrorCode.INCOMPATIBLE_GRAIN) {
                throw e;
            }
            Alternatives.Advice advice =
                    alternatives.advise(
                            query,
                            frame == null ? QuestionFrame.fromQuery(query, List.of()) : frame,
                            model,
                            model,
                            scope,
                            f -> compiles(f, model, scope));
            throw new BiException(
                    ErrorCode.INCOMPATIBLE_GRAIN,
                    advice.reason()
                            + (advice.questions().isEmpty()
                                    ? "，请调整指标、分组或筛选条件"
                                    : "，可以改为：" + String.join("、", advice.questions())));
        }
        return new Bound(query, text, refs(compiled, "metric:"), refs(compiled, "dim:"));
    }

    private boolean compiles(QuestionFrame f, SemanticModel model, Scope scope) {
        try {
            queries.compile(f.toQuery(), model, scope);
            return true;
        } catch (BiException e) {
            return false;
        }
    }

    /** Queries may name metrics by a synonym; entries keep the keys caliber changes look for. */
    private static List<String> refs(CompiledQuery compiled, String kind) {
        return compiled.columns().stream()
                .filter(c -> c.ref().startsWith(kind))
                .map(c -> c.ref().substring(kind.length()))
                .distinct()
                .toList();
    }

    /** The query as the semq/v1 parser reads it back; cache and timeout are the asker's business. */
    private String write(SemanticQuery q) {
        SemanticQuery plain =
                new SemanticQuery(
                        q.version(),
                        q.dataset(),
                        q.metrics(),
                        q.derived(),
                        q.dimensions(),
                        q.filters(),
                        q.having(),
                        q.time(),
                        q.orderBy(),
                        q.limit(),
                        null);
        ObjectNode tree = json.valueToTree(plain);
        SemanticQuery.Options options = q.options();
        if (options != null) {
            ObjectNode o = tree.putObject("options").put("rollup", options.rollup());
            if (options.nullFill() != null) {
                o.put("null_fill", options.nullFill());
            }
        }
        return json.writeValueAsString(tree);
    }

    private VerifiedTrial trial(
            String question,
            Bound bound,
            SemanticModel model,
            Scope scope,
            @Nullable String engine,
            List<VerifiedWording> wordings) {
        QuestionFrame frame = QuestionFrame.fromQuery(bound.query(), List.of());
        return new VerifiedTrial(
                question,
                bound.text(),
                FrameText.conditions(frame, model).stream()
                        .map(FrameText.Condition::label)
                        .toList(),
                notes(bound.query()),
                engine,
                queries.execute(bound.query(), model, scope),
                model.version(),
                wordings);
    }

    /** What the condition chips leave out, so nobody confirms a query on half of its meaning. */
    private static List<String> notes(SemanticQuery q) {
        List<String> out = new ArrayList<>();
        var time = q.time();
        var range = time == null ? null : time.range();
        if (range != null && range.start() != null) {
            out.add("时间固定为 " + range.start() + " 至 " + range.end() + "，以后再问也不会随日期变化");
        }
        FilterNode filters = q.filters();
        FilterNode having = q.having();
        if (filters != null && !shown(filters, List.of("eq", "in", "ne", "not_in"))
                || having != null && !QuestionFrame.fromQuery(q, List.of()).limits(q)
                || !QuestionFrame.fromQuery(q, List.of()).derived().equals(q.derived())
                || q.metrics().stream().anyMatch(m -> m.caliber() != null)) {
            out.add("查询包含条件标签未列出的筛选、计算或指定口径，请展开语义查询核对");
        }
        return out;
    }

    /** Condition chips only show plain conditions that must all hold, one of a kind per field. */
    private static boolean shown(FilterNode n, List<String> ops) {
        List<FilterNode> and = n.and();
        if (and != null) {
            return and.stream().allMatch(x -> shown(x, ops))
                    && n.leaves().stream()
                                    .map(x ->
                                            x.field()
                                                    + (List.of("eq", "in").contains(x.op())
                                                            ? ""
                                                            : x.op()))
                                    .distinct()
                                    .count()
                            == n.leaves().size();
        }
        return n.isLeaf() && ops.contains(n.op());
    }

    private VerifiedQuery entry(String id, String text, Bound bound, Scope scope) {
        return new VerifiedQuery(
                id,
                text,
                SemanticModelLoader.questionHash(text),
                bound.text(),
                bound.metrics(),
                bound.dimensions(),
                scope.userId(),
                0,
                clock.instant(),
                VerifiedQueryStatus.ACTIVE,
                scope.tenant());
    }

    private static VerifiedQuestion view(VerifiedQuery q, SemanticModel model) {
        boolean shared = q.tenant() == null;
        return new VerifiedQuestion(
                q.id(),
                q.question(),
                q.status(),
                q.metrics().stream()
                        .map(k -> model.metric(k).map(m -> m.name()).orElse(k))
                        .toList(),
                shared,
                q.verifiedBy(),
                shared ? null : q.lastVerified());
    }

    private static String words(String question) {
        String q = question.strip();
        if (q.isEmpty() || q.length() > QuestionService.MAX_QUESTION) {
            throw invalid("问句需为 1–" + QuestionService.MAX_QUESTION + " 字");
        }
        return q;
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    private static void requireSteward(Scope scope) {
        if (!scope.hasRole(Scope.DATA_STEWARD) && !scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有数据管理员可以维护已验证问句");
        }
    }
}

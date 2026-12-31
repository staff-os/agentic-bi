package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.OntologyPaths.hidden;
import static io.staffos.app.intelligence.OntologyPaths.invalid;

import io.staffos.agent.AgentService;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.app.intelligence.BusinessQuery.Measure;
import io.staffos.app.intelligence.BusinessQuery.Plan;
import io.staffos.app.intelligence.BusinessQuery.Selection;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 仅使用当前用户已确认的对象和条件。一次性选项在内存中短时保存，不持久化取值。 */
@Service
public class BusinessExplorer {
    public record Term(String key, String name) {}

    public record ObjectCard(
            Ref ref,
            String label,
            String key,
            String grain,
            String timeRole,
            List<Term> metrics,
            List<Term> groups,
            List<String> properties) {}

    public record PathCard(
            Ref ref,
            Ref source,
            Ref target,
            String label,
            String mode,
            @Nullable String precision,
            List<Term> groups) {}

    public record Browse(List<ObjectCard> objects, List<PathCard> paths) {}

    public record ValueOption(String id, String label) {}

    public record Prepared(String id, String title, List<String> descriptions, Instant expires) {}

    public record Execute(String session, String id, List<String> datasets) {}

    private record Ticket(
            Selection selection,
            @Nullable String value,
            String actor,
            String access,
            long version,
            Instant expires,
            boolean ready,
            String epochs,
            long revision) {}

    private final ConcurrentHashMap<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final SemanticRepository semantics;
    private final BusinessQuery planner;
    private final QueryService queries;
    private final OntologyPaths paths;
    private final AgentService agent;
    private final SessionEventStore events;
    private final OntologyEffect effects;
    private final BusinessPlanCheck planCheck;
    private static final Pattern DEFINITION =
            Pattern.compile("^(?:什么是(.{1,64}?)|(.{1,64}?)(?:是什么|的定义|的业务定义|有哪些属性|有哪些关系))[？?。]?$");

    public BusinessExplorer(
            SemanticRepository semantics,
            BusinessQuery planner,
            QueryService queries,
            OntologyPaths paths,
            AgentService agent,
            SessionEventStore events,
            OntologyEffect effects,
            BusinessPlanCheck planCheck) {
        this.planCheck = planCheck;
        this.effects = effects;
        this.semantics = semantics;
        this.planner = planner;
        this.queries = queries;
        this.paths = paths;
        this.agent = agent;
        this.events = events;
    }

    public Browse catalog(Scope scope, List<String> datasets) {
        agent.limitedTo(datasets, scope);
        var model = semantics.current(scope);
        var objects = new ArrayList<ObjectCard>();
        var relations = new ArrayList<PathCard>();
        for (var a : model.ontologyAssets()) {
            if (!OntologyPaths.fits(model, a, datasets)
                    || !OntologyCatalog.visible(model, scope, a)) {
                continue;
            }
            var link = a.relation();
            if (link == null) {
                var metrics =
                        a.metricRefs().stream()
                                .map(key -> new Term(key, model.metric(key).orElseThrow().name()))
                                .toList();
                var profile = a.profile();
                objects.add(
                        new ObjectCard(
                                OntologyPaths.ref(a),
                                a.label(),
                                a.key(),
                                Objects.requireNonNullElse(a.grain(), ""),
                                profile == null
                                        ? Objects.requireNonNullElse(a.occurredAt(), "指标默认日期")
                                        : profile.timeRole(),
                                metrics,
                                groups(model, scope, a),
                                a.properties().stream()
                                        .map(OntologyAsset.Property::role)
                                        .toList()));
            } else {
                var target = OntologyPaths.resolve(model, scope, link.target(), datasets);
                var approved =
                        groups(model, scope, target).stream()
                                .filter(g ->
                                        target.properties().stream()
                                                .anyMatch(p ->
                                                        model.dataset(target.dataset())
                                                                .orElseThrow()
                                                                .field(p.field())
                                                                .filter(f ->
                                                                        g.key()
                                                                                .equals(
                                                                                        f
                                                                                                .dimension()))
                                                                .isPresent()))
                                .toList();
                relations.add(
                        new PathCard(
                                OntologyPaths.ref(a),
                                link.source(),
                                link.target(),
                                a.label(),
                                link.timeBinding().mode().name(),
                                link.timeBinding().precision(),
                                approved));
            }
        }
        return new Browse(objects, relations);
    }

    private static List<Term> groups(SemanticModel model, Scope scope, OntologyAsset asset) {
        var dataset = model.dataset(asset.dataset()).orElseThrow();
        return dataset.fields().stream()
                .map(f -> f.dimension())
                .filter(Objects::nonNull)
                .distinct()
                .filter(k -> OntologyPaths.allowed(model, scope, asset, k))
                .map(k -> new Term(k, model.dimension(k).orElseThrow().name()))
                .toList();
    }

    /** 完整匹配定义问题时只发对话事件，不改写混合请求或猜测同名定义。 */
    public boolean explain(String session, String question, Scope scope, List<String> datasets) {
        var model = semantics.current(scope);
        if (model.ontologyAssets().isEmpty()) {
            return false;
        }
        var matcher = DEFINITION.matcher(question.strip());
        if (!matcher.matches()) {
            return false;
        }
        String name = (matcher.group(1) == null ? matcher.group(2) : matcher.group(1)).strip();
        var mode = effects.setting(scope).mode();
        if (mode == OntologyEffect.Mode.OFF) {
            return false;
        }
        var entries = catalog(scope, datasets);
        var matches =
                entries.objects().stream()
                        .filter(a -> a.label().equals(name) || a.key().equals(name))
                        .toList();
        if (matches.isEmpty()) {
            return false;
        }
        if (mode == OntologyEffect.Mode.SHADOW) {
            return false;
        }
        String text =
                matches.size() > 1
                        ? "有多个同名定义，请在业务对象中选择标识："
                                + String.join("、", matches.stream().map(ObjectCard::key).toList())
                        : describe(matches.getFirst(), entries);
        events.append(
                session,
                EventType.USER_MESSAGE,
                Map.of(
                        "text",
                        question,
                        "fresh",
                        true,
                        "datasets",
                        agent.limitedTo(datasets, scope)));
        events.append(session, EventType.INTENT, Map.of("intent", "METADATA"));
        var reply =
                events.append(
                        session,
                        EventType.DIALOGUE,
                        Map.of(
                                "text",
                                text,
                                "visibility",
                                scope.permissionFingerprint(),
                                "catalogVersion",
                                String.valueOf(model.version())));
        effects.record(
                scope,
                reply,
                matches.stream().map(ObjectCard::ref).toList(),
                mode.name(),
                matches.size() == 1,
                matches.size() > 1);
        events.append(session, EventType.TURN_DONE, Map.of());
        return true;
    }

    private static String describe(ObjectCard card, Browse catalog) {
        List<String> lines = new ArrayList<>();
        lines.add(card.label() + " · " + card.grain() + "，时间含义：" + card.timeRole());
        if (!card.properties().isEmpty()) {
            lines.add("属性：" + String.join("、", card.properties()));
        }
        if (!card.metrics().isEmpty()) {
            lines.add("指标：" + String.join("、", card.metrics().stream().map(Term::name).toList()));
        }
        var names =
                catalog.paths().stream()
                        .filter(p -> p.source().equals(card.ref()) || p.target().equals(card.ref()))
                        .map(PathCard::label)
                        .toList();
        if (!names.isEmpty()) {
            lines.add("关系：" + String.join("、", names));
        }
        return String.join("。", lines);
    }

    private SemanticModel authorize(Scope scope, Selection request) {
        BusinessQuery.requireSelection(request);
        planner.requireEnabled(scope, request);
        try {
            agent.session(request.session(), scope);
        } catch (io.staffos.common.BiException unavailable) {
            throw hidden();
        }
        agent.limitedTo(request.datasets(), scope);
        return semantics.current(scope);
    }

    public List<ValueOption> values(Scope scope, Selection request) {
        long revision = planner.revision(scope.tenant());
        var model = authorize(scope, request);
        String filter = request.filterKey();
        if (filter == null || request.option() != null) {
            throw hidden();
        }
        planner.plan(model, scope, request.withoutOption(null), null);
        String epochs = epochs(model, request);
        java.util.Set<String> available = null;
        for (Measure selected : request.measures()) {
            var asset = OntologyPaths.resolve(model, scope, selected.asset(), request.datasets());
            if (!OntologyPaths.allowed(model, scope, asset, filter)
                    || !asset.metricRefs().contains(selected.metric())) {
                throw hidden();
            }
            var dataset = model.dataset(asset.dataset()).orElseThrow();
            var values =
                    queries.values(filter, dataset, model, scope, List.of())
                            .filter(QueryService.DimensionValues::complete)
                            .orElseThrow(() -> invalid("AMBIGUOUS_OBJECT", "取值无法完整核对，请选择更明确的字段"));
            if (available == null) {
                available = new java.util.LinkedHashSet<>(values.values());
            } else {
                available.retainAll(values.values());
            }
        }
        var dim = model.dimension(filter).orElseThrow(OntologyPaths::hidden);
        var unique = new LinkedHashMap<String, String>();
        for (String value : Objects.requireNonNull(available)) {
            String label = dim.text(value);
            if (unique.putIfAbsent(label, value) != null || !dim.normalize(value).equals(value)) {
                throw invalid("AMBIGUOUS_OBJECT", "有重名或编码冲突，请选择可区分的字段");
            }
        }
        if (revision != planner.revision(scope.tenant())
                || !epochs.equals(epochs(model, request))) {
            throw OntologyPaths.changed();
        }
        return unique.entrySet().stream()
                .map(e ->
                        new ValueOption(
                                keep(scope, model, request, e.getValue(), false, epochs, revision),
                                e.getKey()))
                .toList();
    }

    private String epochs(SemanticModel model, Selection request) {
        return Hashing.sha256(
                request.measures().stream()
                        .map(m ->
                                model.ontologyAsset(m.asset().id())
                                        .flatMap(a -> model.dataset(a.dataset()))
                                        .map(d -> queries.currentDataVersion(d.dataSource()))
                                        .orElseThrow(OntologyPaths::hidden))
                        .distinct()
                        .toList()
                        .toString());
    }

    private String keep(
            Scope scope,
            SemanticModel model,
            Selection request,
            @Nullable String value,
            boolean ready,
            String epochs,
            long revision) {
        if (tickets.size() > 20000) {
            throw invalid("TOO_MANY_CHOICES", "暂时无法保留更多选项，请稍后重试");
        }
        String key = UUID.randomUUID().toString();
        tickets.put(
                key,
                new Ticket(
                        request,
                        value,
                        actor(scope),
                        queries.accessFingerprint(scope),
                        model.version(),
                        Instant.now().plusSeconds(300),
                        ready,
                        epochs,
                        revision));
        return key;
    }

    private static String actor(Scope scope) {
        return scope.tenant() + "/" + scope.userId();
    }

    private Ticket consume(
            String key, Scope scope, String session, List<String> datasets, boolean ready) {
        var t = key == null ? null : tickets.get(key);
        if (t == null
                || t.ready() != ready
                || !t.actor().equals(actor(scope))
                || !session.equals(t.selection().session())
                || !t.selection().datasets().equals(datasets)
                || t.expires().isBefore(Instant.now())) {
            throw hidden();
        }
        paths.current(scope, t.version(), t.access());
        if (planner.revision(scope.tenant()) != t.revision()
                || !epochs(semantics.current(scope), t.selection()).equals(t.epochs())
                || !tickets.remove(key, t)) {
            throw hidden();
        }
        return t;
    }

    public Prepared prepare(Scope scope, Selection request) {
        return prepare(scope, request, planner.revision(scope.tenant()));
    }

    private Prepared prepare(Scope scope, Selection request, long revision) {
        var model = authorize(scope, request);
        String value = null;
        if (request.option() != null) {
            var choice =
                    consume(request.option(), scope, request.session(), request.datasets(), false);
            var original = request.withoutOption();
            if (!choice.selection().equals(original)) {
                throw hidden();
            }
            value = choice.value();
        }
        var plan = planner.plan(model, scope, request, value);
        if (revision != planner.revision(scope.tenant())) {
            throw OntologyPaths.changed();
        }
        String id = keep(scope, model, request, value, true, epochs(model, request), revision);
        return new Prepared(id, plan.title(), plan.descriptions(), tickets.get(id).expires());
    }

    /** 对象问句只生成一次性计划，确认前不执行，也不将原始问句写入示例或学习记录。 */
    public Prepared interpret(Scope scope, String session, String text, List<String> datasets) {
        if (text == null
                || text.isBlank()
                || text.length() > 320
                || session == null
                || session.isBlank()) {
            throw invalid("MISSING_CONDITIONS", "请指定会话和完整的对象问题");
        }
        long revision = planner.revision(scope.tenant());
        boolean facts = planner.enabled(scope.tenant(), false);
        boolean history = planner.enabled(scope.tenant(), true);
        if (!facts && !history) {
            throw invalid("PILOT_DISABLED", "尚未启用对象问题预览");
        }
        var model = semantics.current(scope);
        var request =
                ObjectQuestion.interpret(
                        session, text, datasets, catalog(scope, datasets), model, queries);
        paths.current(scope, model.version(), queries.accessFingerprint(scope));
        return prepareInterpreted(scope, request, revision);
    }

    Prepared prepareInterpreted(Scope scope, Selection request, long revision) {
        boolean facts = planner.enabled(scope.tenant(), false);
        boolean history = planner.enabled(scope.tenant(), true);
        if (request.links().isEmpty() && !facts
                || !request.links().isEmpty() && !history
                || request.measures().size() > 1 && !facts) {
            throw invalid("PILOT_DISABLED", "该对象分析能力尚未启用");
        }
        return prepare(scope, request, revision);
    }

    void forget(Prepared prepared) {
        tickets.remove(prepared.id());
    }

    private record Executed(Plan plan, QueryResult result) {}

    public QueryResult run(Scope scope, Execute request) {
        return execute(scope, request, false).result();
    }

    private Executed execute(Scope scope, Execute request, boolean chat) {
        if (request.session() == null) {
            throw hidden();
        }
        var ticket = consume(request.id(), scope, request.session(), request.datasets(), true);
        var selection = ticket.selection();
        var model = authorize(scope, selection);
        var plan = planner.plan(model, scope, selection, ticket.value());
        if (chat) {
            planCheck.verify(model, selection, plan);
        }
        var result = queries.execute(plan.query(), plan.view(), scope);
        paths.current(scope, ticket.version(), ticket.access());
        if (ticket.revision() != planner.revision(scope.tenant())
                || !ticket.epochs().equals(epochs(model, selection))) {
            throw OntologyPaths.changed();
        }
        planner.plan(semantics.current(scope), scope, selection, ticket.value());
        agent.session(request.session(), scope);
        return new Executed(plan, result);
    }

    public void answer(
            Scope scope, Execute request, java.util.function.UnaryOperator<QueryResult> mask) {
        var ticket = request.id() == null ? null : tickets.get(request.id());
        if (ticket == null
                || !ticket.actor().equals(actor(scope))
                || !ticket.selection().session().equals(request.session())) {
            throw hidden();
        }
        try (var pending =
                agent.businessRouter()
                        .reserveTurn(
                                request.session(),
                                scope,
                                () -> emit(scope, request, mask, false, false))) {
            pending.submit(Runnable::run);
        }
    }

    void confirm(
            Scope scope,
            Execute request,
            java.util.function.UnaryOperator<QueryResult> mask,
            boolean clarified) {
        emit(scope, request, mask, true, clarified);
    }

    private void emit(
            Scope scope,
            Execute request,
            java.util.function.UnaryOperator<QueryResult> mask,
            boolean chat,
            boolean clarified) {
        var execution = execute(scope, request, chat);
        var plan = execution.plan();
        var result = mask.apply(execution.result());
        String session = request.session();
        var payload = new LinkedHashMap<String, Object>();
        payload.put(
                "text",
                result.rows().isEmpty()
                        ? "当前范围没有数据"
                        : result.truncated()
                                ? "已按确认的业务定义取数，仅展示部分结果。"
                                : "已按确认的业务定义取数，共 " + result.rowCount() + " 行。");
        payload.put("result", result);
        payload.put("source", "ontology");
        payload.put("understood", plan.descriptions());
        payload.put("objectRefs", plan.references());
        payload.put("readAccess", plan.access());
        if (plan.references().size() == 1) {
            payload.put("query", plan.query());
        }
        if (!chat) {
            events.append(
                    session,
                    EventType.USER_MESSAGE,
                    Map.of(
                            "text",
                            plan.title(),
                            "fresh",
                            true,
                            "datasets",
                            agent.limitedTo(request.datasets(), scope)));
            events.append(session, EventType.INTENT, Map.of("intent", "QUERY"));
        }
        var answer = events.append(session, EventType.ANSWER, payload);
        effects.record(
                scope,
                answer,
                plan.references(),
                "MANUAL",
                !result.truncated(),
                clarified,
                chat ? "CHAT" : "FORM");
        events.append(session, EventType.TURN_DONE, Map.of());
    }

    @Scheduled(fixedDelayString = "PT5M")
    public void expire() {
        tickets.entrySet().removeIf(e -> e.getValue().expires().isBefore(Instant.now()));
    }
}

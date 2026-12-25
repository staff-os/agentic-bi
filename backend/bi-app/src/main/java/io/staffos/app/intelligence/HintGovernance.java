package io.staffos.app.intelligence;

import io.staffos.app.config.HintSettings;
import io.staffos.app.intelligence.HintStore.Book;
import io.staffos.app.intelligence.HintStore.Concept;
import io.staffos.app.intelligence.HintStore.HintReplay;
import io.staffos.app.intelligence.HintStore.Proposal;
import io.staffos.app.intelligence.HintStore.Release;
import io.staffos.app.intelligence.HintStore.State;
import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Hint;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** 业务概念一次改一条，恢复版本一次替换整份目录。只接受服务器生成的运行结果。 */
@Service
public class HintGovernance {
    public record Edit(
            String id,
            String name,
            String metric,
            String definition,
            String source,
            List<String> phrases,
            List<String> positive,
            List<String> negative,
            boolean enabled,
            Hint.@Nullable Topic topic) {
        public Edit(
                String id,
                String name,
                String metric,
                String definition,
                String source,
                List<String> phrases,
                List<String> positive,
                List<String> negative,
                boolean enabled) {
            this(id, name, metric, definition, source, phrases, positive, negative, enabled, null);
        }
    }

    public record DraftRequest(String requestId, long base, long generation, Edit concept) {}

    public record RestoreRequest(String requestId, long base) {}

    public record HintReviewRequest(
            long generation, String runId, String comment, boolean acceptLoss) {}

    public record Target(
            String key,
            String name,
            String caliber,
            String unit,
            String domain,
            String domainName) {
        static Target of(Metric m, SemanticModel model) {
            return new Target(
                    m.key(),
                    m.name(),
                    m.defaultCaliber(),
                    m.unit(),
                    m.domain(),
                    model.domain(m.domain()).map(d -> d.name()).orElse(m.domain()));
        }
    }

    public record Mapping(String metric, Hint.@Nullable Topic topic, List<String> phrases) {}

    public record RuntimeView(
            String tenant,
            boolean canManage,
            HintRuntime.Setting setting,
            List<HintRuntime.Counts> counts,
            List<Mapping> configured) {}

    public record Version(
            long version,
            String title,
            String author,
            String reviewer,
            java.time.Instant createdAt,
            String proposal) {}

    public record Workspace(
            String user,
            HintSettings.Mode mode,
            long version,
            List<Target> metrics,
            Book active,
            List<Proposal> proposals,
            List<Version> history,
            RuntimeView runtime) {}

    private final HintStore store;
    private final io.staffos.modeling.DatasetStore datasets;
    private final SharedSemantics models;
    private final HintReplayService tests;
    private final HintSettings settings;
    private final HintRuntime runtime;
    private final Clock clock;
    private static final Pattern PRIVATE =
            Pattern.compile(
                    "[0-9]{7}|@|https?://|[<>]|[;]|(?i)\\b(select|drop|insert|update|delete)\\b");

    public HintGovernance(
            HintStore store,
            io.staffos.modeling.DatasetStore datasets,
            SharedSemantics models,
            HintReplayService tests,
            HintSettings settings,
            HintRuntime runtime,
            Clock clock) {
        this.runtime = runtime;
        this.store = store;
        this.datasets = datasets;
        this.models = models;
        this.tests = tests;
        this.settings = settings;
        this.clock = clock;
    }

    private static BiException bad(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    private static BiException denied() {
        return new BiException(ErrorCode.PERMISSION_DENIED, "需要数据管理员权限，且提交与审批必须由不同人员完成");
    }

    private SharedSemantics.View view(Scope scope) {
        if (!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD)) {
            throw denied();
        }
        return catalog(scope);
    }

    SharedSemantics.View catalog(Scope scope) {
        models.refresh();
        var shared = models.view().forTenant(scope.tenant());
        // 基础目录由部署共享，自建和文件数据集须明确属于当前租户或被标记为共享。
        var allowed = new HashSet<String>();
        shared.base().datasets().forEach(ds -> allowed.add(ds.key()));
        datasets.list(scope.tenant()).stream()
                .filter(r ->
                        r.published() != null
                                && (r.tenant().equals(scope.tenant()) || "*".equals(r.tenant())))
                .forEach(r -> allowed.add(r.key()));
        var model = shared.model();
        var limited = model.toBuilder().version(model.version());
        for (var metric : model.metrics()) {
            if (!allowed.containsAll(model.datasetsOf(metric.key()))) {
                limited.removeMetric(metric.key());
            }
        }
        return new SharedSemantics.View(shared.revision(), limited.build(), shared.base());
    }

    static Hint.@Nullable Measure unit(Metric m) {
        return switch (m.unit() == null ? "" : m.unit()) {
            case "CNY" -> Hint.Measure.AMOUNT;
            case "件" -> Hint.Measure.ITEMS;
            case "单" -> Hint.Measure.ORDERS;
            case "%" -> Hint.Measure.RATE;
            default -> null;
        };
    }

    private static boolean visible(Book book, Scope scope, SemanticModel model) {
        return book.concepts().stream()
                .allMatch(c ->
                        model.metric(c.metric())
                                .filter(m -> SemanticSearch.queryable(model, m, scope))
                                .isPresent());
    }

    private static void requireVisible(Book book, Scope scope, SemanticModel model) {
        if (!visible(book, scope, model)) {
            throw HintStore.missing();
        }
    }

    public Workspace workspace(Scope scope) {
        var model = view(scope).model();
        var head = store.head(scope.tenant());
        var targets =
                model.metrics().stream()
                        .filter(m -> unit(m) != null && SemanticSearch.queryable(model, m, scope))
                        .map(m -> Target.of(m, model))
                        .toList();
        var active =
                new Book(
                        head.book().concepts().stream()
                                .filter(c -> visible(new Book(List.of(c)), scope, model))
                                .toList());
        var proposals =
                store.proposals(scope.tenant()).stream()
                        .filter(p -> visible(p.candidate(), scope, model))
                        .filter(p -> p.state() != State.PUBLISHED)
                        .limit(60)
                        .toList();
        var versions =
                store.history(scope.tenant()).stream()
                        .filter(r -> visible(r.book(), scope, model))
                        .map(r ->
                                new Version(
                                        r.version(),
                                        r.title(),
                                        r.author(),
                                        r.reviewer(),
                                        r.createdAt(),
                                        r.proposal()))
                        .toList();
        var setting = runtime.current(scope.tenant());
        var configured =
                settings.entries().stream()
                        .filter(h -> h.tenant().equals(scope.tenant()))
                        .filter(h ->
                                model.metric(h.metric())
                                        .filter(h::matches)
                                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                                        .isPresent())
                        .map(h -> new Mapping(h.metric(), h.topic(), h.phrases()))
                        .toList();
        var info =
                new RuntimeView(
                        scope.tenant(),
                        scope.isAdmin(),
                        setting,
                        runtime.counts(scope.tenant()),
                        configured);
        return new Workspace(
                scope.userId(),
                setting.mode(),
                head.version(),
                targets,
                active,
                proposals,
                versions,
                info);
    }

    public Release version(Scope scope, long version) {
        var model = view(scope).model();
        var release = store.release(scope.tenant(), version);
        requireVisible(release.book(), scope, model);
        return release;
    }

    public Proposal detail(Scope scope, String id) {
        var model = view(scope).model();
        var p = store.get(scope.tenant(), id);
        requireVisible(p.candidate(), scope, model);
        requireVisible(store.release(scope.tenant(), p.base()).book(), scope, model);
        return p;
    }

    public HintReplay run(Scope scope, String id) {
        var model = view(scope).model();
        var run = store.replay(scope.tenant(), id);
        var p = detail(scope, run.proposal());
        if (!p.runId().equals(run.id()) || !visible(p.candidate(), scope, model)) {
            throw HintStore.missing();
        }
        return run;
    }

    private static String id(Scope scope, String request) {
        if (request == null || !request.matches("[A-Za-z0-9_-]{8,64}")) {
            throw bad("请提供请求标识");
        }
        return "hp_" + Hashing.sha256(scope.userId() + "|" + request).substring(0, 32);
    }

    private static String clean(String text, int max) {
        if (text == null
                || text.isBlank()
                || text.length() > max
                || PRIVATE.matcher(text).find()
                || text.chars().anyMatch(Character::isISOControl)) {
            throw bad("请填写简短、脱敏的业务内容，不含账号、链接、SQL 或控制字符");
        }
        return text.strip();
    }

    private static List<String> lines(List<String> input, int max, int size) {
        if (input == null || input.isEmpty() || input.size() > max) {
            throw bad("短语、正例和反例均须填写，且不能超过各自上限");
        }
        var lines = input.stream().map(s -> clean(s, size)).toList();
        if (lines.stream().map(Hint::normalize).distinct().count() != lines.size()) {
            throw bad("同一组内容不能重复");
        }
        return lines;
    }

    private static Concept concept(Edit edit, String key, Scope scope, SemanticModel model) {
        if (edit == null || edit.metric() == null) {
            throw bad("请选择目标指标");
        }
        Metric m =
                model.metric(edit.metric())
                        .filter(t -> SemanticSearch.queryable(model, t, scope))
                        .orElseThrow(HintStore::missing);
        Hint.Measure measure = unit(m);
        if (measure == null) {
            throw bad("目前支持元、件、单和百分比指标");
        }
        var topic = edit.topic();
        if (topic != null && !compatible(topic, measure)) {
            throw bad("组合主题与指标单位不匹配，请核对目标指标");
        }
        var c =
                new Concept(
                        key,
                        clean(edit.name(), 40),
                        m.key(),
                        m.defaultCaliber(),
                        m.domain(),
                        measure,
                        clean(edit.definition(), 80),
                        clean(edit.source(), 80),
                        lines(edit.phrases(), 16, 40),
                        lines(edit.positive(), 6, 120),
                        lines(edit.negative(), 6, 120),
                        edit.enabled(),
                        topic);
        try {
            c.hint(scope.tenant());
        } catch (IllegalArgumentException e) {
            throw bad("短语限 2 至 40 个文字或数字");
        }
        return c;
    }

    private static boolean compatible(Hint.Topic topic, Hint.Measure measure) {
        return switch (topic) {
            case REFUND -> measure == Hint.Measure.AMOUNT;
            case STOCK -> measure == Hint.Measure.ITEMS;
            case TRADE -> measure == Hint.Measure.AMOUNT || measure == Hint.Measure.ORDERS;
            case CONVERSION -> measure == Hint.Measure.RATE;
        };
    }

    private static void validate(Book book, Scope scope, SemanticModel model) {
        requireVisible(book, scope, model);
        if (book.concepts().size() > 24) {
            throw bad("每租户最多维护 24 个概念");
        }
        var names = new HashSet<String>();
        var labels = new HashSet<String>();
        var phrases = new HashSet<String>();
        int cases = 0;
        for (Concept c : book.concepts()) {
            if (!names.add(Hint.normalize(c.name()))) {
                throw bad("概念名称重复");
            }
            if (!c.enabled()) {
                continue;
            }
            var metric = model.metric(c.metric()).orElseThrow(HintStore::missing);
            if (!c.hint(scope.tenant()).matches(metric)
                    || model.caliber(c.caliber())
                            .filter(k -> k.status() == CaliberStatus.ACTIVE)
                            .isEmpty()) {
                throw bad("目标口径已变化，请重新编辑概念并核对目标");
            }
            for (String phrase : c.phrases()) {
                if (c.positive().stream()
                        .noneMatch(q -> Hint.normalize(q).contains(Hint.normalize(phrase)))) {
                    throw bad("每个触发短语至少需要一条包含该短语的正例");
                }
                if (!phrases.add(c.metric() + "|" + Hint.normalize(phrase))) {
                    throw bad("同一指标的短语重复");
                }
            }
            for (String q :
                    java.util.stream.Stream.concat(c.positive().stream(), c.negative().stream())
                            .toList()) {
                if (!labels.add(c.metric() + "|" + Hint.normalize(q))) {
                    throw bad("同一指标的例题有重复或正反例冲突");
                }
                cases++;
            }
        }
        if (cases > 120) {
            throw bad("本租户启用的正反例合计不能超过 120 条");
        }
    }

    private Release parent(Scope scope, long expected, SemanticModel model) {
        var head = store.head(scope.tenant());
        if (head.version() != expected) {
            throw HintStore.conflict();
        }
        requireVisible(head.book(), scope, model);
        return head;
    }

    private void requireEditable(Scope scope, String id, String key, DraftRequest req) {
        var previous = detail(scope, id);
        if (!previous.author().equals(scope.userId())) {
            throw denied();
        }
        if (previous.generation() != req.generation()
                || previous.base() != req.base()
                || !previous.change().equals(key)
                || previous.restoreFrom() != null
                || previous.state() == State.REJECTED
                || previous.state() == State.PUBLISHED) {
            throw HintStore.conflict();
        }
    }

    public Proposal save(Scope scope, @Nullable String proposalId, DraftRequest req) {
        var model = view(scope).model();
        var head = parent(scope, req.base(), model);
        String id = proposalId == null ? id(scope, req.requestId()) : proposalId;
        Edit edit = req.concept();
        if (edit == null) {
            throw bad("缺少概念");
        }
        if (!id.matches("hp_[a-f0-9]{32}")) {
            throw HintStore.missing();
        }
        boolean create =
                edit.id() == null
                        || edit.id().isBlank()
                        || proposalId != null && edit.id().equals("hc_" + id.substring(3));
        String key = create ? "hc_" + id.substring(3) : edit.id();
        if (proposalId != null) {
            requireEditable(scope, id, key, req);
        }
        var concepts = new ArrayList<>(head.book().concepts());
        var item = concept(edit, key, scope, model);
        if (create && !item.enabled()) {
            throw bad("新概念必须启用");
        }
        if (!create && !concepts.removeIf(c -> c.id().equals(key))) {
            throw HintStore.missing();
        }
        if (head.book().concepts().contains(item)) {
            throw bad("未发现概念变化");
        }
        concepts.add(item);
        var candidate = new Book(concepts);
        validate(candidate, scope, model);
        String title = (create ? "新增" : item.enabled() ? "修改" : "停用") + "「" + item.name() + "」";
        var next =
                new Proposal(
                        id,
                        proposalId == null ? 1 : req.generation() + 1,
                        head.version(),
                        title,
                        scope.userId(),
                        clock.instant(),
                        key,
                        null,
                        candidate,
                        State.DRAFT,
                        "",
                        "",
                        "");
        return proposalId == null
                ? store.create(scope.tenant(), next)
                : store.save(scope.tenant(), next);
    }

    public Proposal restore(Scope scope, long target, RestoreRequest req) {
        var model = view(scope).model();
        var head = parent(scope, req.base(), model);
        if (target >= head.version() || target < 0) {
            throw bad("请选择早于当前版本的历史版本");
        }
        var book = version(scope, target).book();
        validate(book, scope, model);
        return store.create(
                scope.tenant(),
                new Proposal(
                        id(scope, req.requestId()),
                        1,
                        head.version(),
                        "恢复至 v" + target,
                        scope.userId(),
                        clock.instant(),
                        "",
                        target,
                        book,
                        State.DRAFT,
                        "",
                        "",
                        ""));
    }

    public HintReplay evaluate(Scope scope, String id, long generation) {
        var view = view(scope);
        var p = detail(scope, id);
        if (!p.author().equals(scope.userId())) {
            throw denied();
        }
        var head = parent(scope, p.base(), view.model());
        if (p.state() == State.PUBLISHED || p.state() == State.REJECTED) {
            throw HintStore.conflict();
        }
        long policy = store.policy(scope.tenant());
        if (!p.runId().isEmpty() && generation == p.generation() - 1) {
            var prior = store.replay(scope.tenant(), p.runId());
            if (prior.digest().equals(tests.digest(scope.tenant(), p, view, policy))) {
                return prior;
            }
        }
        if (p.generation() != generation) {
            throw HintStore.conflict();
        }
        validate(p.candidate(), scope, view.model());
        var run = tests.compare(scope, p, head.book(), view, policy);
        if (store.learned(scope.tenant(), id)) {
            run = run.requireGain();
        }
        store.record(
                scope.tenant(),
                p.next(
                        run.passed() ? State.READY : State.BLOCKED,
                        run.id(),
                        "",
                        "",
                        clock.instant()),
                run);
        return run;
    }

    public Proposal review(Scope scope, String id, HintReviewRequest req, boolean approve) {
        var view = view(scope);
        Proposal p = detail(scope, id);
        if (p.author().equals(scope.userId())) {
            throw denied();
        }
        if (p.state() != State.READY
                || req.generation() != p.generation()
                || !p.runId().equals(req.runId())) {
            throw HintStore.conflict();
        }
        if (!approve) {
            return store.save(
                    scope.tenant(),
                    p.next(
                            State.REJECTED,
                            p.runId(),
                            scope.userId(),
                            clean(req.comment(), 160),
                            clock.instant()));
        }
        var head = parent(scope, p.base(), view.model());
        validate(p.candidate(), scope, view.model());
        var run = store.replay(scope.tenant(), p.runId());
        long policy = store.policy(scope.tenant());
        if (!run.passed()
                || !run.proposal().equals(p.id())
                || !run.digest().equals(tests.digest(scope.tenant(), p, view, policy))) {
            throw HintStore.conflict();
        }
        if ((run.regressions() > 0 || p.restoreFrom() != null) && !req.acceptLoss()) {
            throw bad("请确认回滚或停用对旧问法的影响");
        }
        // 审批人用自己的实时权限重新回放，不复用提交人的授权结果。
        var verified = tests.compare(scope, p, head.book(), view, policy);
        if (store.learned(scope.tenant(), id)) {
            verified = verified.requireGain();
        }
        if (!verified.passed()
                || verified.regressions() > run.regressions()
                || !verified.digest().equals(run.digest())) {
            throw HintStore.conflict();
        }
        var next =
                p.next(
                        State.PUBLISHED,
                        p.runId(),
                        scope.userId(),
                        req.comment() == null || req.comment().isBlank()
                                ? ""
                                : clean(req.comment(), 160),
                        clock.instant());
        store.publish(
                scope.tenant(),
                next,
                run,
                new Release(
                        p.base() + 1,
                        p.base(),
                        id,
                        p.title(),
                        p.author(),
                        scope.userId(),
                        next.updatedAt(),
                        p.candidate()));
        return next;
    }
}

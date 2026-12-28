package io.staffos.monitor;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.dashboard.DashboardService;
import io.staffos.dashboard.DashboardService.DashboardView;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.monitor.AlertEvaluator.Check;
import io.staffos.monitor.AlertEvaluator.Finding;
import io.staffos.monitor.AlertEvaluator.Outcome;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.monitor.MonitorItem.Kind;
import io.staffos.monitor.MonitorRun.Status;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.monitor.MonitorSpec.SubscriptionSpec;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.DependentAssetProvider;
import io.staffos.semantic.service.DependentAssetProvider.AssetUse;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.support.CronExpression;

/**
 * Subscriptions and alert rules: who may create and change them, what a valid one is, running them
 * on schedule or on demand, and pausing ones that keep failing.
 */
public final class MonitorService implements DependentAssetProvider {
    /** Consecutive failed runs after which an item pauses itself. */
    static final int MAX_FAILURES = 5;

    private static final Duration INBOX_KEEP = Duration.ofDays(90);

    private final MailOutbox outbox;
    private final MonitorStore store;
    private final InboxStore inbox;
    private final UserDirectory directory;
    private final DashboardService dashboards;
    private final QueryService queries;
    private final SemanticRepository semantics;
    private final Clock clock;
    private final ZoneId zone;
    private final Deliverer deliverer;
    private final AlertEvaluator evaluator;
    private final SubscriptionRunner subscriptions;
    private final AlertRunner alerts;
    private volatile java.util.function.Consumer<TaskCycle.Event> cycleObserver = event -> {};

    public void observeCycles(java.util.function.Consumer<TaskCycle.Event> observer) {
        cycleObserver = observer;
    }

    private TaskCycle cycle(MonitorItem item, Instant fired, boolean manual, Instant first) {
        return new TaskCycle(
                new TaskCycle.Key(
                        item.tenant(),
                        item.id(),
                        item.kind().name(),
                        fired,
                        manual,
                        first,
                        item.spec().cadence().cron(),
                        zone.getId()),
                cycleObserver);
    }

    private volatile Instant lastPurge = Instant.EPOCH;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private volatile DataReadiness readiness = DataReadiness.ALWAYS;

    public MonitorService(
            MonitorStore store,
            InboxStore inbox,
            UserDirectory directory,
            MailOutbox mail,
            DashboardService dashboards,
            QueryService queries,
            SemanticRepository semantics,
            Clock clock,
            ZoneId zone) {
        this.store = store;
        this.inbox = inbox;
        this.directory = directory;
        this.dashboards = dashboards;
        this.queries = queries;
        this.semantics = semantics;
        this.clock = clock;
        this.zone = zone;
        this.outbox = mail;
        this.deliverer = new Deliverer(inbox, mail, clock);
        this.evaluator = new AlertEvaluator(queries);
        this.subscriptions = new SubscriptionRunner(dashboards, deliverer, zone);
        this.alerts = new AlertRunner(evaluator, deliverer);
    }

    /** Where scheduled sends learn whether their data is updated; by default it always is. */
    public void useReadiness(DataReadiness check) {
        this.readiness = check;
    }

    /**
     * Lets alert rules that ask for it explain what they found.
     *
     * @param perDay automatic analyses each person gets a day
     */
    public void useAnalyst(AlertAnalyst analyst, AnalysisLog log, int perDay) {
        alerts.use(new AlertAnalyses(analyst, log, perDay, clock, zone));
    }

    /** Follows anomalies from the first alert to the recovery. */
    public void useIncidents(AlertIncidents followed) {
        alerts.follow(followed);
    }

    /**
     * An item as listed.
     *
     * @param item the stored item
     * @param kind subscription or alert
     * @param cadence when it runs, as it reads
     * @param next next scheduled run, or null when paused
     * @param target dashboard title or metric name
     * @param condition the alert condition as it reads, or null for subscriptions
     * @param last the latest run, or null
     * @param canEdit whether the caller may change it
     * @param waiting why a due run is being held for its data, or null
     */
    public record ItemView(
            MonitorItem item,
            Kind kind,
            String cadence,
            @Nullable Instant next,
            String target,
            @Nullable String condition,
            @Nullable MonitorRun last,
            boolean canEdit,
            @Nullable String waiting) {}

    /**
     * A user who can receive messages.
     *
     * @param user user id
     * @param name display name
     * @param email whether e-mail can reach them
     */
    public record Recipient(String user, String name, boolean email, List<String> routes) {}

    /**
     * A trial of an alert rule: what it would find now, for the caller.
     *
     * @param period the period checked, as it reads
     * @param checks one row per value
     */
    public record Trial(String period, List<TrialRow> checks, @Nullable String qualityNote) {}

    /**
     * One value of a trial.
     *
     * @param member split value, or null
     * @param value formatted value
     * @param base formatted comparison value, or null
     * @param rate formatted change, or null
     * @param fired whether it would fire
     * @param conditions what each condition found, in the rule's order
     */
    public record TrialRow(
            @Nullable String member,
            String value,
            @Nullable String base,
            @Nullable String rate,
            boolean fired,
            List<TrialCondition> conditions) {}

    /**
     * One condition of a trial.
     *
     * @param label the condition as it reads
     * @param met whether it holds
     * @param judged whether there was enough data to tell
     * @param detail the change or the normal range, or why it could not be judged
     */
    public record TrialCondition(
            String label, boolean met, boolean judged, @Nullable String detail) {}

    // ------------------------------------------------------------------ access

    public static boolean canCreate(Scope s) {
        return DashboardService.canCreate(s);
    }

    private static boolean canEdit(MonitorItem i, Scope s) {
        return i.tenant().equals(s.tenant()) && (s.isAdmin() || i.owner().equals(s.userId()));
    }

    private MonitorItem editable(Scope s, String id) {
        MonitorItem i =
                store.find(id)
                        .filter(x -> x.tenant().equals(s.tenant()))
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "订阅或告警不存在"));
        if (!canEdit(i, s)) {
            // Others' items are not revealed.
            throw new BiException(ErrorCode.NOT_FOUND, "订阅或告警不存在");
        }
        return i;
    }

    private static void requireCreate(Scope s) {
        if (!canCreate(s)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "查看者不能新建订阅或告警");
        }
    }

    // ------------------------------------------------------------------ reads

    public List<ItemView> list(Scope s, @Nullable Kind kind) {
        return store.list(s.tenant()).stream()
                .filter(i -> canEdit(i, s))
                .filter(i -> kind == null || i.kind() == kind)
                .sorted(Comparator.comparing(MonitorItem::createdAt).reversed())
                .map(i -> view(i, s))
                .toList();
    }

    public ItemView get(Scope s, String id) {
        return view(editable(s, id), s);
    }

    public List<MonitorRun> runs(Scope s, String id) {
        return store.runs(editable(s, id).id(), MonitorStore.KEEP_RUNS);
    }

    /** Users of the caller's tenant who can be recipients. */
    public List<Recipient> recipients(Scope s) {
        Instant now = clock.instant();
        return directory.list(s.tenant()).stream()
                .filter(p -> !p.stale(now))
                .map(p ->
                        new Recipient(
                                p.userId(),
                                p.name(),
                                hasEmail(p),
                                java.util.Arrays.stream(Channel.values())
                                        .filter(Channel::external)
                                        .filter(c -> outbox.configured(s.tenant(), p.userId(), c))
                                        .map(c -> c.name().toLowerCase(java.util.Locale.ROOT))
                                        .toList()))
                .toList();
    }

    private static boolean hasEmail(UserProfile p) {
        String email = p.email();
        return email != null && !email.isBlank();
    }

    private ItemView view(MonitorItem i, Scope s) {
        MonitorSpec spec = i.spec();
        String target;
        String condition = null;
        if (spec instanceof AlertSpec a) {
            target =
                    semantics.current(s).metric(a.metric()).map(m -> m.name()).orElse(a.metric())
                            + (a.splitBy() == null ? "" : " · 按" + dimensionName(a.splitBy(), s));
            condition = a.conditions().label(Values::number);
        } else {
            SubscriptionSpec sub = (SubscriptionSpec) spec;
            target = dashboardTitle(s, sub.dashboard());
        }
        List<MonitorRun> last = store.runs(i.id(), 1);
        return new ItemView(
                i,
                i.kind(),
                spec.cadence().label(),
                i.enabled() ? next(i) : null,
                target,
                condition,
                last.isEmpty() ? null : last.get(0),
                canEdit(i, s),
                waiting(i));
    }

    /** Why a due run is being held, when it is. */
    private @Nullable String waiting(MonitorItem i) {
        Instant due = i.enabled() && i.spec().readiness().hold() ? next(i) : null;
        if (due == null || due.isAfter(clock.instant())) {
            return null;
        }
        DataReadiness.Check c = check(i);
        if (c.ready()) {
            return null;
        }
        Instant until = due.plus(Duration.ofHours(i.spec().readiness().maxHours()));
        return "等待数据更新：" + c.reason() + "（最晚等到 " + TIME.format(until.atZone(zone)) + "）";
    }

    /** The readiness of the item's data; ready when it cannot be told. */
    DataReadiness.Check check(MonitorItem i) {
        try {
            List<String> metrics;
            LocalDate through = null;
            if (i.spec() instanceof AlertSpec a) {
                metrics = List.of(a.metric());
                through = a.grain().period(today())[1];
            } else {
                metrics = subscriptionMetrics(i);
            }
            return readiness.check(i.tenant(), metrics, through);
        } catch (RuntimeException e) {
            return DataReadiness.Check.READY;
        }
    }

    private List<String> subscriptionMetrics(MonitorItem i) {
        SubscriptionSpec sub = (SubscriptionSpec) i.spec();
        UserProfile owner = recipient(i.tenant(), i.owner());
        DashboardSpec board = dashboards.get(owner.scope(), sub.dashboard()).published();
        if (board == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (DashboardSpec.Widget w : board.widgets()) {
            SemanticQuery q = w.query();
            if (q != null && (sub.widgets().isEmpty() || sub.widgets().contains(w.id()))) {
                q.metrics().forEach(m -> out.add(m.metric()));
            }
        }
        return out.stream().distinct().toList();
    }

    private String dashboardTitle(Scope s, String id) {
        try {
            DashboardView v = dashboards.get(s, id);
            DashboardSpec shown = v.published() != null ? v.published() : v.draft();
            return shown == null ? id : shown.title();
        } catch (BiException e) {
            return "（看板不可见）";
        }
    }

    private String dimensionName(String key, Scope scope) {
        return semantics.current(scope).dimension(key).map(d -> d.name()).orElse(key);
    }

    // ------------------------------------------------------------------ changes

    public ItemView create(Scope s, String name, MonitorSpec spec) {
        requireCreate(s);
        String n = MonitorRules.name(name);
        Kind kind = spec instanceof AlertSpec ? Kind.ALERT : Kind.SUBSCRIPTION;
        long mine =
                store.list(s.tenant()).stream()
                        .filter(i -> i.owner().equals(s.userId()) && i.kind() == kind)
                        .count();
        if (mine >= MonitorRules.MAX_PER_OWNER) {
            throw MonitorRules.invalid(
                    "",
                    "每人最多 "
                            + MonitorRules.MAX_PER_OWNER
                            + (kind == Kind.ALERT ? " 条告警规则" : " 个订阅"));
        }
        check(s, spec);
        Instant now = clock.instant();
        MonitorItem item =
                new MonitorItem(
                        Ids.newId(kind == Kind.ALERT ? "al" : "sub"),
                        s.tenant(),
                        s.userId(),
                        n,
                        spec,
                        true,
                        null,
                        0,
                        null,
                        now,
                        now,
                        1);
        store.insert(item);
        return view(item, s);
    }

    public ItemView update(Scope s, String id, long version, String name, MonitorSpec spec) {
        MonitorItem i = editable(s, id);
        if (i.version() != version) {
            throw conflict();
        }
        if (i.kind() != (spec instanceof AlertSpec ? Kind.ALERT : Kind.SUBSCRIPTION)) {
            throw MonitorRules.invalid("type", "不能把订阅改成告警，或反之");
        }
        check(owner(i, s), spec);
        MonitorItem saved =
                store.update(i.withSpec(MonitorRules.name(name), spec, clock.instant()))
                        .orElseThrow(MonitorService::conflict);
        alerts.changed(i, spec);
        return view(saved, s);
    }

    public void delete(Scope s, String id) {
        store.delete(editable(s, id).id());
        alerts.deleted(id);
    }

    public ItemView setEnabled(Scope s, String id, boolean on) {
        MonitorItem i = editable(s, id);
        MonitorItem changed = i.withEnabled(on, null, clock.instant());
        if (on) {
            // Resuming starts from now: no burst of runs for the time it was paused.
            changed = changed.withFired(clock.instant());
        }
        return view(store.update(changed).orElseThrow(MonitorService::conflict), s);
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "已被其他人修改，请刷新后重试");
    }

    /** The creator's scope when they are the caller, else from the directory (admins editing). */
    private Scope owner(MonitorItem i, Scope caller) {
        if (i.owner().equals(caller.userId())) {
            return caller;
        }
        return directory
                .find(i.tenant(), i.owner())
                .map(UserProfile::scope)
                .orElseThrow(() -> new BiException(ErrorCode.CONFLICT, "创建人不在用户目录中，无法校验"));
    }

    /** Checks a spec against the dashboards, the semantic layer and the directory. */
    void check(Scope owner, MonitorSpec spec) {
        MonitorRules.validate(spec);
        List<UserProfile> people = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (String u : spec.recipients()) {
            for (Channel channel : spec.channels()) {
                if (channel.external() && !outbox.configured(owner.tenant(), u, channel)) {
                    throw MonitorRules.invalid("channels", "收件人未配置所选企业推送渠道");
                }
            }
            Optional<UserProfile> p = directory.find(owner.tenant(), u);
            if (p.isEmpty() || p.get().stale(clock.instant())) {
                unknown.add(u);
            } else {
                people.add(p.get());
            }
        }
        if (!unknown.isEmpty()) {
            throw MonitorRules.invalid(
                    "recipients", "以下收件人不在用户目录中（需要近 30 天登录过平台）：" + String.join("、", unknown));
        }
        if (spec instanceof AlertSpec a) {
            checkAlert(owner, a);
        } else {
            checkSubscription(owner, (SubscriptionSpec) spec, people);
        }
    }

    private void checkSubscription(Scope owner, SubscriptionSpec sub, List<UserProfile> people) {
        DashboardSpec board = dashboards.get(owner, sub.dashboard()).published();
        if (board == null) {
            throw MonitorRules.invalid("dashboard", "看板尚未发布，发布后才能订阅");
        }
        Set<String> ids = new LinkedHashSet<>();
        if (board.widgets().stream()
                .anyMatch(w ->
                        w.goal() && (sub.widgets().isEmpty() || sub.widgets().contains(w.id())))) {
            throw MonitorRules.invalid("widgets", "目标进度暂不支持订阅，请单独选择其他组件");
        }
        board.widgets().forEach(w -> ids.add(w.id()));
        for (String w : sub.widgets()) {
            if (!ids.contains(w)) {
                throw MonitorRules.invalid("widgets", "看板没有这个组件：" + w);
            }
        }
        if (sub.filters().time() != null && board.filters().time() == null) {
            throw MonitorRules.invalid("filters.time", "看板没有时间筛选器");
        }
        Set<String> dims = new LinkedHashSet<>();
        board.filters().dimensions().forEach(f -> dims.add(f.dimension()));
        for (String d : sub.filters().dimensions().keySet()) {
            if (!dims.contains(d)) {
                throw MonitorRules.invalid(
                        "filters.dimensions", "看板没有「" + dimensionName(d, owner) + "」筛选器");
            }
        }
        List<String> blind = new ArrayList<>();
        for (UserProfile p : people) {
            if (!canView(p, sub.dashboard())) {
                blind.add(p.name() + "（" + p.userId() + "）");
            }
        }
        if (!blind.isEmpty()) {
            throw MonitorRules.invalid(
                    "recipients", "以下收件人无法查看该看板，请先把看板设为全员可见：" + String.join("、", blind));
        }
    }

    private boolean canView(UserProfile p, String dashboard) {
        try {
            return dashboards.get(p.scope(), dashboard).published() != null;
        } catch (BiException e) {
            return false;
        }
    }

    /** 转用前只试编译告警的取数计划，不投递也不执行。 */
    public void previewAlert(Scope owner, AlertSpec alert) {
        requireCreate(owner);
        checkAlert(owner, alert);
    }

    private void checkAlert(Scope owner, AlertSpec a) {
        SemanticModel model = semantics.current(owner);
        if (model.metric(a.metric()).isEmpty()) {
            throw MonitorRules.invalid("metric", "指标不存在：" + a.metric());
        }
        String split = a.splitBy();
        if (split != null && model.dimension(split).isEmpty()) {
            throw MonitorRules.invalid("splitBy", "维度不存在：" + split);
        }
        for (String d : a.where().keySet()) {
            if (model.dimension(d).isEmpty()) {
                throw MonitorRules.invalid("where", "维度不存在：" + d);
            }
        }
        try {
            for (SemanticQuery q : evaluator.queries(a)) {
                queries.compile(q, model, owner);
            }
        } catch (BiException e) {
            throw new BiException(
                    e.code() == ErrorCode.PERMISSION_DENIED ? e.code() : ErrorCode.INVALID_REQUEST,
                    "告警查询不正确：" + e.getMessage(),
                    Map.of("field", "metric"));
        }
    }

    // ------------------------------------------------------------------ trial

    /** What the rule finds now for the caller; nothing is sent. */
    public Trial tryAlert(Scope s, AlertSpec a) {
        requireCreate(s);
        MonitorRules.validate(
                new AlertSpec(
                        a.metric(),
                        a.grain(),
                        a.where(),
                        a.splitBy(),
                        a.conditions(),
                        a.time(),
                        List.of(s.userId()),
                        Set.of(Channel.INBOX),
                        Readiness.NONE));
        checkAlert(s, a);
        Outcome o = evaluator.evaluate(a, s, today());
        List<TrialRow> rows = new ArrayList<>();
        for (Check c : o.checks()) {
            Finding change =
                    c.findings().stream()
                            .filter(f -> f.condition().kind() == Condition.Kind.CHANGE)
                            .findFirst()
                            .orElse(null);
            Double base = change == null ? null : change.base();
            Double rate = change == null ? null : change.rate();
            rows.add(
                    new TrialRow(
                            c.member(),
                            Values.cell(c.value(), o.metric()),
                            base == null ? null : Values.cell(base, o.metric()),
                            rate == null ? null : Values.percent(rate),
                            c.fired(),
                            c.findings().stream()
                                    .map(f ->
                                            new TrialCondition(
                                                    f.condition()
                                                            .label(v -> Values.cell(v, o.metric())),
                                                    f.met(),
                                                    f.reason() == null,
                                                    f.detail(o.metric())))
                                    .toList()));
        }
        String period =
                a.grain().phrase()
                        + "（"
                        + o.start()
                        + (o.start().equals(o.end()) ? "" : " ~ " + o.end())
                        + "）";
        var check = o.quality();
        return new Trial(
                period, rows, check != null && check.needsAttention() ? check.note() : null);
    }

    // ------------------------------------------------------------------ running

    /** Runs an item now, outside its schedule. */
    public MonitorRun runNow(Scope s, String id) {
        MonitorItem i = editable(s, id);
        Instant now = clock.instant();
        return observed(i, now, true, null, now);
    }

    /** A run skipped because the data was still late at the end of the hold. */
    private MonitorRun skipped(MonitorItem item, Instant firedAt, String reason) {
        MonitorRun run =
                new MonitorRun(
                        Ids.newId("run"),
                        item.id(),
                        firedAt,
                        false,
                        Status.SKIPPED,
                        "等待数据超时，本次未发送：" + reason,
                        List.of(),
                        clock.instant());
        store.addRun(run);
        return run;
    }

    /**
     * Runs every enabled item whose next fire time has passed. Missed fire times collapse into one
     * run for the latest of them. Called every minute by one instance.
     */
    public List<MonitorRun> tick() {
        Instant now = clock.instant();
        List<MonitorRun> ran = new ArrayList<>();
        for (MonitorItem i : store.list("*")) {
            if (!i.enabled()) {
                continue;
            }
            Instant due = next(i);
            if (due == null || due.isAfter(now)) {
                continue;
            }
            CronExpression cron = CronExpression.parse(i.spec().cadence().cron());
            ZonedDateTime latest = due.atZone(zone);
            ZonedDateTime n = cron.next(latest);
            while (n != null && !n.toInstant().isAfter(now)) {
                latest = n;
                n = cron.next(latest);
            }
            String late = null;
            if (i.spec().readiness().hold()) {
                DataReadiness.Check c = check(i);
                if (!c.ready()) {
                    Readiness r = i.spec().readiness();
                    if (now.isBefore(latest.toInstant().plus(Duration.ofHours(r.maxHours())))) {
                        cycle(i, latest.toInstant(), false, due).record("WAITING");
                        continue;
                    }
                    late = c.reason();
                    if (r.onTimeout() == Readiness.OnTimeout.SKIP) {
                        Instant fired = latest.toInstant();
                        store.update(i.withFired(fired))
                                .ifPresent(x -> {
                                    ran.add(skipped(x, fired, c.reason()));
                                    cycle(x, fired, false, due).record("SKIPPED");
                                });
                        continue;
                    }
                }
            }
            Optional<MonitorItem> claimed = store.update(i.withFired(latest.toInstant()));
            if (claimed.isEmpty()) {
                continue;
            }
            ran.add(observed(claimed.get(), latest.toInstant(), false, late, due));
        }
        if (Duration.between(lastPurge, now).toHours() >= 1) {
            lastPurge = now;
            inbox.purge(now.minus(INBOX_KEEP));
            alerts.purge(now.minus(INBOX_KEEP));
        }
        return ran;
    }

    /** The next scheduled run after the last one (or creation). */
    @Nullable Instant next(MonitorItem i) {
        Instant fired = i.lastFired();
        Instant from = fired == null ? i.createdAt() : fired;
        ZonedDateTime n = CronExpression.parse(i.spec().cadence().cron()).next(from.atZone(zone));
        return n == null ? null : n.toInstant();
    }

    private MonitorRun observed(
            MonitorItem item, Instant fired, boolean manual, @Nullable String late, Instant first) {
        var cycle = cycle(item, fired, manual, first);
        cycle.record("RUNNING");
        var result = cycle.during(() -> run(item, fired, manual, late));
        boolean incomplete =
                result.recipients().stream()
                        .anyMatch(r -> r.status() == Status.FAILED || r.status() == Status.SKIPPED);
        boolean some =
                result.status() == Status.SENT
                        || result.status() == Status.TRIGGERED
                        || result.status() == Status.QUIET;
        cycle.record(some && incomplete ? "PARTIAL" : result.status().name());
        return result;
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), zone);
    }

    /**
     * Runs an item.
     *
     * @param late why the data is still late when the hold ran out and it sends anyway, or null
     */
    private MonitorRun run(
            MonitorItem item, Instant firedAt, boolean manual, @Nullable String late) {
        Function<String, UserProfile> people = user -> recipient(item.tenant(), user);
        List<MessageBlock> footer = footer(item, late);
        RunOutcome out;
        try {
            if (item.spec() instanceof AlertSpec) {
                out = alerts.run(item, people, today(), footer, late != null);
            } else {
                UserProfile owner = recipient(item.tenant(), item.owner());
                out = subscriptions.run(item, owner, people, firedAt, footer);
            }
        } catch (BiException e) {
            out = RunOutcome.failed(String.valueOf(e.getMessage()));
        } catch (RuntimeException e) {
            out = RunOutcome.failed("运行出错");
        }
        MonitorRun run =
                new MonitorRun(
                        Ids.newId("run"),
                        item.id(),
                        firedAt,
                        manual,
                        out.status(),
                        late == null ? out.summary() : "数据未就绪仍发送 · " + out.summary(),
                        out.results(),
                        clock.instant());
        store.addRun(run);
        afterRun(item.id(), run);
        return run;
    }

    /** The 数据截至 line under every message, and a warning when the data is late. */
    private List<MessageBlock> footer(MonitorItem item, @Nullable String late) {
        List<MessageBlock> out = new ArrayList<>();
        if (late != null) {
            out.add(MessageBlock.note("数据可能未更新", late));
        }
        LocalDate latest = check(item).latest();
        if (latest != null) {
            out.add(MessageBlock.text(null, "数据截至 " + latest));
        }
        return out;
    }

    /** A recipient's profile, or an exception that says why they are skipped. */
    private UserProfile recipient(String tenant, String user) {
        UserProfile p =
                directory
                        .find(tenant, user)
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "不在用户目录中（需要登录过平台）"));
        if (p.stale(clock.instant())) {
            throw new BiException(ErrorCode.CONFLICT, "超过 30 天未登录，权限信息已过期");
        }
        return p;
    }

    /** Counts consecutive failures and pauses the item after {@value #MAX_FAILURES}. */
    private void afterRun(String id, MonitorRun run) {
        MonitorItem i = store.find(id).orElse(null);
        if (i == null) {
            return;
        }
        if (run.status() != Status.FAILED) {
            if (i.failures() != 0) {
                store.update(i.withFailures(0));
            }
            return;
        }
        int failures = i.failures() + 1;
        if (failures < MAX_FAILURES || !i.enabled()) {
            store.update(i.withFailures(failures));
            return;
        }
        String reason = "连续 " + MAX_FAILURES + " 次运行失败：" + run.summary();
        MonitorItem paused = i.withFailures(failures).withEnabled(false, reason, clock.instant());
        store.update(paused);
        directory
                .find(i.tenant(), i.owner())
                .ifPresent(owner ->
                        deliverer.deliver(
                                owner,
                                Set.of(Channel.INBOX),
                                InboxMessage.Kind.SYSTEM,
                                i.id(),
                                "pause:" + i.id() + ":" + run.createdAt().getEpochSecond(),
                                "【系统】" + i.name() + " 已自动暂停",
                                new MessageBody(
                                        List.of(
                                                MessageBlock.text(
                                                        null, reason + "。处理后在「订阅与告警」中恢复。")),
                                        List.of(new MessageAction("open_item", "查看", i.id())))));
    }

    // ------------------------------------------------------------------ impact

    @Override
    public List<String> assetsUsing(String metricKey, String tenant) {
        List<String> out = new ArrayList<>();
        for (MonitorItem i : store.list(tenant)) {
            if (i.spec() instanceof AlertSpec a && a.metric().equals(metricKey)) {
                out.add("告警：" + i.name() + "（" + i.id() + "）");
            }
        }
        return out;
    }

    @Override
    public List<AssetUse> usesOf(String metricKey) {
        Set<String> boards = new HashSet<>();
        dashboards.usesOf(metricKey).forEach(u -> boards.add(u.id()));
        List<AssetUse> out = new ArrayList<>();
        for (MonitorItem i : store.list("*")) {
            if (i.spec() instanceof AlertSpec a && a.metric().equals(metricKey)) {
                out.add(new AssetUse("alert", i.id(), i.name(), i.owner(), i.tenant(), false));
            } else if (i.spec() instanceof SubscriptionSpec sub
                    && boards.contains(sub.dashboard())) {
                out.add(
                        new AssetUse(
                                "subscription", i.id(), i.name(), i.owner(), i.tenant(), false));
            }
        }
        return out;
    }
}

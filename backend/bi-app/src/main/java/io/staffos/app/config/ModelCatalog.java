package io.staffos.app.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.nlq.LlmClient;
import io.staffos.app.diagnostics.ModelMeter;
import io.staffos.app.diagnostics.ModelMeter.Origin;
import io.staffos.app.diagnostics.ModelMeter.Target;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.HostPolicy;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 租户配置按版本整体更新。存储对象包含密文，接口只允许返回独立的展示对象。 */
@Service
public class ModelCatalog {
    static final String RULES = "rules";
    static final String ENV = "environment";
    private static final Set<String> PROVIDERS =
            Set.of("OpenAI", "DeepSeek", "Qwen", "Ollama", "Custom");
    private final JdbcClient db;
    private final JsonMapper json;
    private final SecretCipher cipher;
    private final HostPolicy hosts;
    private final boolean environment;
    private final boolean fastQwen;
    private final Counter usageDropped;
    private final PlatformProperties.Llm deployment;
    private ModelMeter meter;

    @org.springframework.beans.factory.annotation.Autowired
    void observe(ModelMeter meter) {
        this.meter = meter;
    }

    Target target(String tenant, Settings settings, String id) {
        if (ENV.equals(id)) {
            return Target.of(
                    tenant, Origin.DEPLOYMENT, ENV, deployment.baseUrl(), deployment.model());
        }
        Entry model = find(settings, id);
        return Target.of(
                tenant, Origin.TENANT, id + "-" + model.provider(), model.url(), model.model());
    }

    public record DiagnosticTarget(String name, Origin origin) {}

    public java.util.Map<String, DiagnosticTarget> diagnosticTargets(Scope scope) {
        admin(scope);
        var settings = read(scope.tenant()).settings();
        var out = new java.util.LinkedHashMap<String, DiagnosticTarget>();
        for (var entry : settings.models()) {
            out.put(
                    target(scope.tenant(), settings, entry.id()).key(),
                    new DiagnosticTarget(entry.name(), Origin.TENANT));
        }
        if (environment) {
            out.put(
                    target(scope.tenant(), settings, ENV).key(),
                    new DiagnosticTarget("部署模型", Origin.DEPLOYMENT));
        }
        return out;
    }

    <T> T observe(
            Target target,
            ModelMeter.Purpose purpose,
            boolean backup,
            java.util.function.Supplier<T> action,
            java.util.function.Predicate<T> fallback) {
        return meter == null
                ? action.get()
                : meter.observe(target, purpose, backup, action, fallback);
    }

    public ModelCatalog(
            JdbcClient db,
            JsonMapper json,
            DataSourceProperties data,
            PlatformProperties platform,
            MeterRegistry registry,
            @org.springframework.beans.factory.annotation.Value("${BI_LLM_QWEN3_FAST:false}")
                    boolean fastQwen) {
        usageDropped = registry.counter("bi.model.usage.dropped");
        this.fastQwen = fastQwen;
        this.db = db;
        this.json = json;
        cipher = new SecretCipher(data.secretKey());
        hosts = new HostPolicy(data.blockedHosts(), true);
        deployment = platform.llm();
        environment = platform.llm() != null && platform.llm().enabled();
    }

    public record ModelRouting(String query, String analysis, String fallback) {
        ModelRouting without(String id) {
            return new ModelRouting(
                    id.equals(query) ? RULES : query,
                    id.equals(analysis) ? RULES : analysis,
                    id.equals(fallback) ? RULES : fallback);
        }
    }

    public record ModelChoice(String id, String name) {}

    public record ModelOptions(List<ModelChoice> models, ModelRouting routing) {}

    public record ModelUsage(
            long calls, long failures, long elapsedMs, long tokens, long reported) {}

    public record ModelView(
            String id,
            String name,
            String provider,
            String url,
            String model,
            int timeout,
            boolean enabled,
            boolean hasKey,
            ModelUsage usage) {}

    public record ModelOverview(long revision, List<ModelView> models, ModelOptions options) {}

    public record ModelDraft(
            String name,
            String provider,
            String url,
            String model,
            int timeout,
            boolean enabled,
            @Nullable String apiKey,
            boolean clearKey) {
        @Override
        public String toString() {
            return "模型配置表单";
        }
    }

    record Entry(
            String id,
            String name,
            String provider,
            String url,
            String model,
            int timeout,
            boolean enabled,
            String encrypted) {}

    record Settings(List<Entry> models, ModelRouting routing) {}

    record Snapshot(long revision, Settings settings) {}

    Snapshot read(String tenant) {
        String initial = environment ? ENV : RULES;
        return db.sql("SELECT revision,payload FROM llm_catalog WHERE tenant=?")
                .param(tenant)
                .query((rs, i) ->
                        new Snapshot(
                                rs.getLong(1), json.readValue(rs.getString(2), Settings.class)))
                .optional()
                .orElseGet(() ->
                        new Snapshot(
                                0,
                                new Settings(
                                        List.of(), new ModelRouting(initial, initial, RULES))));
    }

    private void save(String tenant, long revision, Settings next) {
        String payload = json.writeValueAsString(next);
        if (revision == 0) {
            try {
                db.sql("INSERT INTO llm_catalog(tenant,revision,payload) VALUES(?,1,?)")
                        .params(tenant, payload)
                        .update();
            } catch (DuplicateKeyException ex) {
                throw conflict();
            }
        } else if (db.sql(
                                "UPDATE llm_catalog SET revision=revision+1,payload=? WHERE"
                                        + " tenant=? AND revision=?")
                        .params(payload, tenant, revision)
                        .update()
                != 1) {
            throw conflict();
        }
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "模型配置已变化，请刷新后重试");
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    private static void admin(Scope scope) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可管理大模型");
        }
    }

    public ModelOptions options(Scope scope) {
        return options(read(scope.tenant()).settings());
    }

    ModelOptions options(Settings settings) {
        List<ModelChoice> items = new ArrayList<>();
        items.add(new ModelChoice(RULES, "规则引擎"));
        if (environment) {
            items.add(new ModelChoice(ENV, "部署模型"));
        }
        settings.models().stream()
                .filter(Entry::enabled)
                .map(m -> new ModelChoice(m.id(), m.name()))
                .forEach(items::add);
        return new ModelOptions(
                items, environment ? settings.routing() : settings.routing().without(ENV));
    }

    public void validateSelection(Scope scope, String id) {
        if (!id.isEmpty() && !RULES.equals(id)) {
            requireActive(read(scope.tenant()).settings(), id);
        }
    }

    void requireActive(Settings settings, String id) {
        if (options(settings).models().stream().noneMatch(m -> m.id().equals(id))) {
            throw invalid("该模型不可用，请切换模型或使用系统默认");
        }
    }

    static Entry find(Settings settings, String id) {
        return settings.models().stream()
                .filter(x -> x.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "模型不存在"));
    }

    public ModelOverview overview(Scope scope) {
        admin(scope);
        Snapshot snap = read(scope.tenant());
        Map<String, ModelUsage> usage =
                db
                        .sql("SELECT * FROM llm_usage WHERE tenant=?")
                        .param(scope.tenant())
                        .query((rs, i) ->
                                Map.entry(
                                        rs.getString("model_id"),
                                        new ModelUsage(
                                                rs.getLong("calls"),
                                                rs.getLong("failures"),
                                                rs.getLong("elapsed_ms"),
                                                rs.getLong("tokens"),
                                                rs.getLong("reported"))))
                        .list()
                        .stream()
                        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        var views =
                snap.settings().models().stream()
                        .map(m ->
                                new ModelView(
                                        m.id(),
                                        m.name(),
                                        m.provider(),
                                        m.url(),
                                        m.model(),
                                        m.timeout(),
                                        m.enabled(),
                                        !m.encrypted().isEmpty(),
                                        usage.getOrDefault(m.id(), new ModelUsage(0, 0, 0, 0, 0))))
                        .toList();
        return new ModelOverview(snap.revision(), views, options(snap.settings()));
    }

    @Transactional
    public void upsert(Scope scope, String id, long revision, ModelDraft draft) {
        admin(scope);
        String tenant = scope.tenant();
        var snap = read(tenant);
        if (revision != snap.revision()) {
            throw conflict();
        }
        var old = snap.settings();
        var next = prepare(old, id, draft);
        List<Entry> models = new ArrayList<>(old.models());
        if (models.stream()
                .anyMatch(x -> !x.id().equals(id) && x.name().equalsIgnoreCase(next.name()))) {
            throw invalid("显示名称已存在");
        }
        if (id.isEmpty()) {
            models.add(next);
        } else {
            models.set(models.indexOf(find(old, id)), next);
        }
        save(
                tenant,
                revision,
                new Settings(models, next.enabled() ? old.routing() : old.routing().without(id)));
        if (id.isEmpty()) {
            db.sql("INSERT INTO llm_usage(tenant,model_id) VALUES(?,?)")
                    .params(tenant, next.id())
                    .update();
        }
    }

    @Transactional
    public void delete(Scope scope, String id, long revision) {
        admin(scope);
        var old = read(scope.tenant()).settings();
        var models = new ArrayList<>(old.models());
        models.remove(find(old, id));
        save(scope.tenant(), revision, new Settings(models, old.routing().without(id)));
        db.sql("DELETE FROM llm_usage WHERE tenant=? AND model_id=?")
                .params(scope.tenant(), id)
                .update();
    }

    @Transactional
    public void route(Scope scope, long revision, ModelRouting routing) {
        admin(scope);
        var old = read(scope.tenant()).settings();
        requireActive(old, routing.query());
        requireActive(old, routing.analysis());
        requireActive(old, routing.fallback());
        save(scope.tenant(), revision, new Settings(old.models(), routing));
    }

    private Entry prepare(Settings settings, String id, ModelDraft d) {
        String name = ModelEndpoint.required(d.name(), 60);
        String model = ModelEndpoint.required(d.model(), 150);
        String url = ModelEndpoint.required(d.url(), 500).replaceAll("/+$", "");
        if (d.provider() == null
                || !PROVIDERS.contains(d.provider())
                || d.timeout() < 1
                || d.timeout() > 120
                || name.equals("规则引擎")
                || name.equals("部署模型")
                || name.equals("系统默认")) {
            throw invalid("请检查供应商、显示名称和超时时间");
        }
        ModelEndpoint.endpoint(url);
        String key = d.apiKey();
        String secret = "";
        if (!id.isEmpty()) {
            var previous = find(settings, id);
            secret = previous.encrypted();
            if (!secret.isEmpty()
                    && !d.clearKey()
                    && (key == null || key.isBlank())
                    && !previous.url().equals(url)) {
                throw invalid("地址变更时请重新输入密钥或清除原密钥");
            }
        }
        if (d.clearKey()) {
            secret = "";
        } else if (key != null && !key.isBlank()) {
            secret = cipher.encrypt(ModelEndpoint.required(key, 4096));
        }
        return new Entry(
                id.isEmpty() ? Ids.newId("llm") : id,
                name,
                d.provider(),
                url,
                model,
                d.timeout(),
                d.enabled(),
                secret);
    }

    private CompatibleLlmClient client(Entry model) {
        try {
            if (!hosts.allows(ModelEndpoint.endpoint(model.url()).getHost())) {
                throw invalid("部署策略禁止连接此地址");
            }
        } catch (UnknownHostException ex) {
            throw invalid("模型地址解析失败");
        }
        String key = model.encrypted().isEmpty() ? "" : cipher.decrypt(model.encrypted());
        return new CompatibleLlmClient(model.url(), model.model(), key, model.timeout(), fastQwen);
    }

    public long test(Scope scope, String id, ModelDraft draft) {
        admin(scope);
        var entry = prepare(read(scope.tenant()).settings(), id, draft);
        long start = System.nanoTime();
        try {
            var connection = client(entry);
            if (meter == null) {
                connection.complete("连通性测试，只回答 OK。", "OK");
            } else {
                meter.direct(
                        Target.probe(scope.tenant(), Origin.CHAT_TEST),
                        ModelMeter.Purpose.TEST,
                        () -> connection.complete("连通性测试，只回答 OK。", "OK"));
            }
            return (System.nanoTime() - start) / 1000000;
        } catch (BiException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw invalid("连接测试失败，请检查地址、模型名称、密钥及超时设置");
        }
    }

    /** 每次分析固定一个租户的问数路由。中途路由或密钥变更就放弃本轮建议，禁止静默换供应商。 */
    io.staffos.modeling.SemanticInference.Model modeling(Scope scope) {
        var tenant = scope.tenant();
        var initial = read(tenant);
        var settings = initial.settings();
        String id = options(settings).routing().query();
        requireActive(settings, id);
        if (RULES.equals(id)) {
            throw new IllegalStateException("该租户未启用问数模型");
        }
        var target = target(tenant, settings, id);
        LlmClient client =
                ENV.equals(id)
                        ? new CompatibleLlmClient(
                                deployment.baseUrl(),
                                deployment.model(),
                                deployment.apiKey(),
                                deployment.timeoutSeconds(),
                                fastQwen)
                        : measured(tenant, find(settings, id));
        return (actor, system, user) -> {
            if (!actor.equals(scope) || read(tenant).revision() != initial.revision()) {
                throw new IllegalStateException("建模期间身份或模型已变更");
            }
            return observe(
                    target,
                    ModelMeter.Purpose.MODELING,
                    false,
                    () ->
                            io.staffos.agent.nlq.ModelCallTrace.measure(
                                    () -> client.complete(system, user)),
                    ignored -> false);
        };
    }

    LlmClient measured(String tenant, Entry model) {
        return (system, user) -> {
            long start = System.nanoTime();
            CompatibleLlmClient.Reply reply = null;
            boolean denied = false;
            try {
                reply = client(model).chat(system, user);
                return reply.content();
            } catch (io.staffos.agent.nlq.ModelCallTrace.Blocked denial) {
                denied = true;
                throw denial;
            } finally {
                if (!denied) {
                    recordUsage(tenant, model, reply, (System.nanoTime() - start) / 1000000);
                }
            }
        };
    }

    /** 调用统计只用于使用情况展示。故障时单独计数，不能伪装成模型失败而触发重复调用。 */
    private void recordUsage(
            String tenant, Entry model, CompatibleLlmClient.@Nullable Reply reply, long elapsed) {
        long tokens = reply == null ? -1 : reply.tokens();
        try {
            int updated =
                    db.sql(
                                    "UPDATE llm_usage SET"
                                        + " calls=calls+1,failures=failures+?,elapsed_ms=elapsed_ms+?,tokens=tokens+?,reported=reported+?"
                                        + " WHERE tenant=? AND model_id=?")
                            .params(
                                    reply == null ? 1 : 0,
                                    elapsed,
                                    Math.max(0, tokens),
                                    tokens < 0 ? 0 : 1,
                                    tenant,
                                    model.id())
                            .update();
            if (updated == 1) {
                return;
            }
        } catch (org.springframework.dao.DataAccessException ignored) {
            // 不记录数据库原错、模型地址或租户。
        }
        try {
            usageDropped.increment();
        } catch (RuntimeException ignored) {
            // 用量和采集器同时失效时仍保留实际模型结果。
        }
    }
}

package io.staffos.app.intelligence;

import io.staffos.app.config.DataSourceProperties;
import io.staffos.app.config.ModelEndpoint;
import io.staffos.app.diagnostics.ModelMeter;
import io.staffos.app.diagnostics.ModelMeter.Origin;
import io.staffos.app.diagnostics.ModelMeter.Target;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.HostPolicy;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 每个租户独立选择一个嵌入服务。配置版本随切换递增，旧向量不与新模型混用。 */
@Service
public class EmbeddingSettings {
    private static final String CUSTOM = "custom";
    private static final String INHERIT = "inherit";
    private final JdbcTemplate db;
    private final SecretCipher cipher;
    private final HostPolicy hosts;
    private final EmbeddingClient deployment;
    private ModelMeter meter;

    @org.springframework.beans.factory.annotation.Autowired
    void observe(ModelMeter meter) {
        this.meter = meter;
    }

    private EmbeddingClient observe(String tenant, EmbeddingClient connection, Origin origin) {
        if (meter == null) {
            return connection;
        }
        var version =
                origin == Origin.VECTOR_TEST
                        ? Target.probe(tenant, origin)
                        : Target.of(
                                tenant,
                                origin,
                                Long.toString(connection.revision()),
                                connection.url(),
                                connection.model());
        return connection.observed(meter, version);
    }

    public @Nullable Target diagnosticTarget(Scope scope) {
        admin(scope);
        // 读取计量时不需要解密或构建真实模型连接。
        var c = read(scope.tenant());
        if (CUSTOM.equals(c.source())) {
            return Target.of(
                    scope.tenant(), Origin.VECTOR, Long.toString(c.revision()), c.url(), c.model());
        }
        if (INHERIT.equals(c.source()) && !deployment.url().isBlank()) {
            return Target.of(
                    scope.tenant(),
                    Origin.VECTOR_DEFAULT,
                    Long.toString(deployment.revision()),
                    deployment.url(),
                    deployment.model());
        }
        return null;
    }

    public EmbeddingSettings(
            JdbcTemplate db,
            DataSourceProperties props,
            @Value("${BI_EMBEDDING_URL:}") String url,
            @Value("${BI_EMBEDDING_MODEL:}") String model,
            @Value("${BI_EMBEDDING_KEY:}") String key) {
        this.db = db;
        cipher = new SecretCipher(props.secretKey());
        hosts = new HostPolicy(props.blockedHosts(), true);
        deployment = new EmbeddingClient(url, model, key, 10, 0, 0, hosts);
    }

    public record EmbeddingDraft(
            String url,
            String model,
            int timeout,
            boolean enabled,
            @Nullable String apiKey,
            boolean clearKey) {
        @Override
        public String toString() {
            return "向量模型表单";
        }
    }

    public record EmbeddingView(
            long revision,
            String source,
            String url,
            String model,
            int timeout,
            boolean enabled,
            boolean hasKey,
            int dimensions,
            boolean deploymentAvailable) {}

    public record EmbeddingProbe(int dimensions, long elapsedMs) {}

    private record Config(
            long revision,
            String source,
            String url,
            String model,
            String encrypted,
            int timeout,
            int dimensions) {}

    private static void admin(Scope scope) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可配置向量模型");
        }
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "向量配置已被修改，请刷新后重试");
    }

    private Config read(String tenant) {
        return db
                .query(
                        "SELECT * FROM embedding_config WHERE tenant=?",
                        (rs, i) ->
                                new Config(
                                        rs.getLong("revision"),
                                        rs.getString("source"),
                                        rs.getString("endpoint"),
                                        rs.getString("model_name"),
                                        rs.getString("key_cipher"),
                                        rs.getInt("timeout_seconds"),
                                        rs.getInt("dimensions")),
                        tenant)
                .stream()
                .findFirst()
                .orElseGet(() -> empty(0));
    }

    private static Config empty(long revision) {
        return new Config(revision, INHERIT, "", "", "", 10, 0);
    }

    private EmbeddingClient client(Config c) {
        String key = c.encrypted().isEmpty() ? "" : cipher.decrypt(c.encrypted());
        return new EmbeddingClient(
                c.url(), c.model(), key, c.timeout(), c.dimensions(), c.revision(), hosts);
    }

    @Nullable EmbeddingClient current(String tenant) {
        Config c = read(tenant);
        if (CUSTOM.equals(c.source())) {
            return observe(tenant, client(c), Origin.VECTOR);
        }
        if (INHERIT.equals(c.source()) && !deployment.url().isBlank()) {
            return observe(tenant, deployment, Origin.VECTOR_DEFAULT);
        }
        return null;
    }

    public EmbeddingView get(Scope scope) {
        admin(scope);
        Config c = read(scope.tenant());
        boolean env = !deployment.url().isBlank();
        if (INHERIT.equals(c.source())) {
            return new EmbeddingView(
                    c.revision(),
                    env ? "deployment" : "local",
                    "",
                    env ? deployment.model() : "",
                    10,
                    env,
                    false,
                    0,
                    env);
        }
        return new EmbeddingView(
                c.revision(),
                "custom",
                c.url(),
                c.model(),
                c.timeout(),
                CUSTOM.equals(c.source()),
                !c.encrypted().isEmpty(),
                c.dimensions(),
                env);
    }

    private Config prepare(Scope scope, long revision, EmbeddingDraft d) {
        admin(scope);
        Config old = read(scope.tenant());
        if (old.revision() != revision) {
            throw conflict();
        }
        String url = ModelEndpoint.required(d.url(), 500).replaceAll("/+$", "");
        ModelEndpoint.endpoint(url);
        if (!url.endsWith("/embeddings")) {
            url += url.endsWith("/v1") ? "/embeddings" : "/v1/embeddings";
        }
        if (url.length() > 500 || d.timeout() < 1 || d.timeout() > 120) {
            throw invalid("请检查地址长度和超时时间（1–120 秒）");
        }
        String model = ModelEndpoint.required(d.model(), 150);
        String secret = d.clearKey() ? "" : old.encrypted();
        String key = d.apiKey();
        if (!d.clearKey() && key != null && !key.isBlank()) {
            secret = cipher.encrypt(ModelEndpoint.required(key, 4096));
        } else if (!secret.isEmpty() && !old.url().equals(url)) {
            throw invalid("接口地址变更后请重新输入或清除原密钥");
        }
        return new Config(
                revision + 1,
                d.enabled() ? CUSTOM : "disabled",
                url,
                model,
                secret,
                d.timeout(),
                0);
    }

    private EmbeddingProbe probe(EmbeddingClient connection) {
        long start = System.nanoTime();
        try {
            var vectors = connection.embed(List.of("销售收入", "成交金额"));
            return new EmbeddingProbe(
                    vectors.getFirst().length, (System.nanoTime() - start) / 1000000);
        } catch (RuntimeException ex) {
            throw invalid("向量测试失败，请检查地址、模型名称、密钥及返回的向量格式");
        }
    }

    public EmbeddingProbe test(Scope scope, long revision, EmbeddingDraft draft) {
        return probe(
                observe(
                        scope.tenant(),
                        client(prepare(scope, revision, draft)),
                        Origin.VECTOR_TEST));
    }

    public EmbeddingView save(Scope scope, long revision, EmbeddingDraft draft) {
        var next = prepare(scope, revision, draft);
        int dim =
                draft.enabled()
                        ? probe(observe(scope.tenant(), client(next), Origin.VECTOR_TEST))
                                .dimensions()
                        : 0;
        return store(
                scope,
                revision,
                new Config(
                        next.revision(),
                        next.source(),
                        next.url(),
                        next.model(),
                        next.encrypted(),
                        next.timeout(),
                        dim));
    }

    public EmbeddingView reset(Scope scope, long revision) {
        admin(scope);
        if (read(scope.tenant()).revision() != revision) {
            throw conflict();
        }
        return store(scope, revision, empty(revision + 1));
    }

    private EmbeddingView store(Scope scope, long revision, Config next) {
        if (revision == 0) {
            try {
                db.update(
                        "INSERT INTO"
                            + " embedding_config(tenant,revision,source,endpoint,model_name,key_cipher,timeout_seconds,dimensions)"
                            + " VALUES(?,?,?,?,?,?,?,?)",
                        scope.tenant(),
                        next.revision(),
                        next.source(),
                        next.url(),
                        next.model(),
                        next.encrypted(),
                        next.timeout(),
                        next.dimensions());
            } catch (DuplicateKeyException e) {
                throw conflict();
            }
        } else if (db.update(
                        "UPDATE embedding_config SET"
                            + " revision=?,source=?,endpoint=?,model_name=?,key_cipher=?,timeout_seconds=?,dimensions=?"
                            + " WHERE tenant=? AND revision=?",
                        next.revision(),
                        next.source(),
                        next.url(),
                        next.model(),
                        next.encrypted(),
                        next.timeout(),
                        next.dimensions(),
                        scope.tenant(),
                        revision)
                != 1) {
            throw conflict();
        }
        return get(scope);
    }
}

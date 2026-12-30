package io.staffos.app.store;

import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 为升级前保存的快照补全租户归属。部署目录中的对象共用，数据集及其维度、指标归发布它的租户。两处都找不到来源的对象归属不明，不向任何租户开放，并写入日志供管理员处理。 */
final class SemanticOwners {
    private static final Logger LOG = LoggerFactory.getLogger(SemanticOwners.class);

    private final JdbcClient jdbc;
    private final JsonMapper json;

    SemanticOwners(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private record Published(String tenant, JsonNode spec) {}

    private record Definition(String metric, Optional<String> tenant) {}

    SemanticModel assign(SemanticModel stored, SemanticModel base) {
        var b = stored.toBuilder().version(stored.version());
        for (Owned kind : Owned.values()) {
            keys(stored, kind).stream()
                    .filter(k -> !base.has(kind, k))
                    .forEach(k -> b.own(kind, k, SemanticModel.NOBODY));
        }
        for (Published p : published()) {
            own(b, base, Owned.DATASET, p.spec().path("key").asString(""), p.tenant());
            p.spec()
                    .path("dimensions")
                    .forEach(d ->
                            own(b, base, Owned.DIMENSION, d.path("key").asString(""), p.tenant()));
            p.spec()
                    .path("metrics")
                    .forEach(m ->
                            own(b, base, Owned.METRIC, m.path("key").asString(""), p.tenant()));
            own(b, base, Owned.DATA_SOURCE, p.spec().path("dataSource").asString(""), p.tenant());
        }
        // 表随使用它的数据集归属，后面的数据集不改变先登记者。
        SemanticModel known = b.build();
        for (Dataset ds : known.datasets()) {
            String tenant = known.owner(Owned.DATASET, ds.key()).orElse("*");
            ds.baseTables()
                    .forEach(t ->
                            own(b, base, Owned.TABLE, table(stored, ds.dataSource(), t), tenant));
            ds.joins()
                    .forEach(j ->
                            own(
                                    b,
                                    base,
                                    Owned.TABLE,
                                    table(stored, ds.dataSource(), j.table()),
                                    tenant));
        }
        for (Definition d : definitions()) {
            if (!base.has(Owned.METRIC, d.metric())) {
                String tenant = d.tenant().or(() -> source(known, d.metric())).orElse("*");
                b.own(Owned.METRIC, d.metric(), tenant);
            }
        }
        SemanticModel next = b.version(stored.version()).build();
        Set<String> orphans = new TreeSet<>();
        next.owners()
                .forEach((id, tenant) -> {
                    if (tenant.equals(SemanticModel.NOBODY)) {
                        orphans.add(id);
                    }
                });
        if (!orphans.isEmpty()) {
            LOG.warn("以下语义对象归属不明，暂不向任何租户开放，请重新发布或移回部署目录：{}", orphans);
        }
        return next;
    }

    private static void own(
            SemanticModel.Builder b, SemanticModel base, Owned kind, String key, String tenant) {
        if (!key.isEmpty() && !base.has(kind, key)) {
            b.own(kind, key, tenant);
        }
    }

    private static String table(SemanticModel model, String source, String name) {
        return model.table(source, name).map(t -> t.dataSource() + "." + t.name()).orElse("");
    }

    /** 平台内新建的指标没有记录租户时，沿用其数据来源的归属。 */
    private static Optional<String> source(SemanticModel model, String metric) {
        MetricCaliber c =
                model.metric(metric)
                        .flatMap(m -> model.caliber(String.valueOf(m.defaultCaliber())))
                        .orElse(null);
        if (c == null) {
            return Optional.empty();
        }
        String expression = c.expression();
        return expression == null
                ? model.owner(Owned.DATASET, c.dataset())
                : MetricExpression.metrics(expression).stream()
                        .flatMap(k -> model.datasetsOf(k).stream())
                        .flatMap(ds -> model.owner(Owned.DATASET, ds).stream())
                        .findFirst();
    }

    private static List<String> keys(SemanticModel m, Owned kind) {
        return switch (kind) {
            case DATASET -> m.datasets().stream().map(Dataset::key).toList();
            case DIMENSION -> m.dimensions().stream().map(d -> d.key()).toList();
            case METRIC -> m.metrics().stream().map(x -> x.key()).toList();
            case TABLE -> m.tables().stream().map(t -> t.dataSource() + "." + t.name()).toList();
            case DATA_SOURCE -> m.dataSources().stream().map(s -> s.key()).toList();
            case ONTOLOGY -> m.ontologyAssets().stream().map(a -> a.id()).toList();
            case LOGICAL_VIEW -> m.logicalViews().stream().map(v -> v.key()).toList();
        };
    }

    private List<Published> published() {
        return jdbc.sql(
                        "SELECT tenant, published FROM dataset_model WHERE published IS NOT NULL"
                                + " ORDER BY published_at DESC")
                .query((r, i) -> new Published(r.getString(1), json.readTree(r.getString(2))))
                .list();
    }

    private List<Definition> definitions() {
        return jdbc.sql("SELECT metric_key, tenant FROM metric_definition WHERE active")
                .query((r, i) ->
                        new Definition(r.getString(1), Optional.ofNullable(r.getString(2))))
                .list();
    }
}

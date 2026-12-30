package io.staffos.query.compile;

import static io.staffos.query.compile.RelationBinding.field;
import static io.staffos.query.compile.RelationBinding.refused;
import static io.staffos.query.compile.RelationBinding.table;

import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.SemanticModel;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** 由管理员单独启动的全量校验。数据库只返回计数，重复键原值不会出库。 */
public final class RelationIntegrity {
    private final QueryExecutor executor;
    private final PermissionEngine permissions;

    public RelationIntegrity(QueryExecutor executor, PermissionEngine permissions) {
        this.executor = executor;
        this.permissions = permissions;
    }

    public void identity(SemanticModel model, Scope scope, OntologyAsset asset) {
        identities(model, scope, asset);
    }

    private long identities(SemanticModel model, Scope scope, OntologyAsset asset) {
        var ds = model.dataset(asset.dataset()).orElseThrow();
        full(model, scope, ds);
        long total = unique(ds, asset.identityFields(), scope);
        var profile = asset.profile();
        if (profile != null && profile.stateProperty() != null) {
            var property =
                    asset.properties().stream()
                            .filter(p -> p.id().equals(profile.stateProperty()))
                            .findFirst()
                            .orElseThrow();
            var column = field(ds, property.field(), permissions, scope);
            Sql invalid =
                    new Sql()
                            .add(
                                    "SELECT COUNT(*) FROM "
                                            + table(ds)
                                            + " WHERE "
                                            + column
                                            + " IS NULL OR "
                                            + column
                                            + " NOT IN (");
            for (int i = 0; i < profile.allowedCodes().size(); i++) {
                if (i != 0) {
                    invalid.add(",");
                }
                invalid.param(profile.allowedCodes().get(i));
            }
            if (count(scope, ds, invalid.add(")")) != 0) {
                throw refused("STATE_UNKNOWN", "存在未声明的状态");
            }
        }
        return total;
    }

    public void relation(SemanticModel model, Scope scope, RelationBinding binding) {
        var fact = binding.fact();
        var target = binding.target();
        full(model, scope, fact);
        full(model, scope, target);
        long total = identities(model, scope, binding.sourceObject());
        identity(model, scope, binding.targetObject());
        var r = Objects.requireNonNull(binding.relation().relation());
        var targetKeys = r.keyPairs().stream().map(OntologyAsset.OntologyKeyPair::to).toList();
        var window = Objects.requireNonNull(binding.join().binding()).window();
        if (window == null) {
            unique(target, targetKeys, scope);
        } else {
            periods(target, targetKeys, window, scope);
        }
        if (r.cardinality() == Cardinality.ONE_TO_ONE) {
            unique(
                    fact,
                    r.keyPairs().stream().map(OntologyAsset.OntologyKeyPair::from).toList(),
                    scope);
        }
        String keys =
                binding.sourceObject().identityFields().stream()
                        .map(k -> fact.baseAlias() + "." + field(fact, k, permissions, scope))
                        .collect(Collectors.joining(", "));
        // 只统计恰好命中一次的完整事实身份。外连接的缺失列在部分库会被填成默认值，
        // 不能用目标列非空来判断命中。先逐组核验，避免一条漏配与另一条重复相互抵消。
        var covered =
                new Sql()
                        .add(
                                "SELECT COUNT(*) FROM (SELECT 1 AS valid_key FROM "
                                        + table(fact)
                                        + " "
                                        + fact.baseAlias()
                                        + " INNER JOIN "
                                        + table(target)
                                        + " "
                                        + binding.join().alias()
                                        + " ON ")
                        .add(BaseTables.condition(fact, binding.join(), binding.dialect()))
                        .add(" GROUP BY " + keys + " HAVING COUNT(*) = 1) matched_once");
        if (count(scope, fact, covered) != total) {
            throw refused("UNMATCHED_FACT", "存在未匹配或重复匹配的事实，已停止关联");
        }
    }

    private void full(SemanticModel model, Scope scope, Dataset ds) {
        permissions.requireDomain(model, ds.domain(), scope, "全量检查");
        if (!scope.isAdmin() || !permissions.rowFilters(model, ds, scope).isEmpty()) {
            throw refused("SCOPE_UNPROVEN", "需要具备完整授权的租户管理员启动数据校验");
        }
        if (ds.customSql() || ds.family() != null) {
            throw refused("UNSUPPORTED_BINDING", "无法证明主表版本固定");
        }
    }

    private long unique(Dataset ds, List<String> fields, Scope scope) {
        List<String> cols = fields.stream().map(k -> field(ds, k, permissions, scope)).toList();
        var total = count(scope, ds, new Sql().add("SELECT COUNT(*) FROM " + table(ds)));
        if (total == 0) {
            throw refused("NO_ROWS", "空表无法证明身份唯一");
        }
        var missing =
                cols.stream()
                        .map(c -> "COUNT(" + c + ") <> COUNT(*)")
                        .collect(Collectors.joining(" OR "));
        var sql =
                new Sql()
                        .add(
                                "SELECT COUNT(*) FROM (SELECT 1 AS bad FROM "
                                        + table(ds)
                                        + " GROUP BY ")
                        .add(String.join(", ", cols))
                        .add(" HAVING COUNT(*) <> 1 OR " + missing + ") invalid_key");
        if (count(scope, ds, sql) > 0) {
            throw refused("DUPLICATE_KEY", "身份字段有重复或缺失");
        }
        return total;
    }

    private void periods(Dataset ds, List<String> keys, Dataset.Window window, Scope scope) {
        String start = window.startColumn();
        String end = window.endColumn();
        List<String> cols = keys.stream().map(k -> field(ds, k, permissions, scope)).toList();
        String empty = cols.stream().map(k -> k + " IS NULL").collect(Collectors.joining(" OR "));
        if (count(
                        scope,
                        ds,
                        new Sql()
                                .add(
                                        "SELECT COUNT(*) FROM "
                                                + table(ds)
                                                + " WHERE "
                                                + empty
                                                + " OR "
                                                + start
                                                + " IS NULL OR "
                                                + start
                                                + " >= "
                                                + end))
                > 0) {
            throw refused("INVALID_INTERVAL", "自然键或有效期为空，或结束时间不晚于开始时间");
        }
        // 同一自然键的前面全部区间都要检查，避免只看上一行漏掉嵌套的长区间。
        String over =
                " OVER (PARTITION BY "
                        + String.join(", ", cols)
                        + " ORDER BY "
                        + start
                        + " ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING)";
        String key =
                "SELECT "
                        + start
                        + " AS begins, COUNT(*)"
                        + over
                        + " AS previous_rows, MAX("
                        + end
                        + ")"
                        + over
                        + " AS last_end,MAX(CASE WHEN "
                        + end
                        + " IS NULL THEN 1 ELSE 0 END)"
                        + over
                        + " AS had_open FROM "
                        + table(ds);
        if (count(
                        scope,
                        ds,
                        new Sql()
                                .add(
                                        "SELECT COUNT(*) FROM ("
                                                + key
                                                + ") history_rows WHERE previous_rows>0 AND"
                                                + " (had_open=1 OR last_end>begins)"))
                > 0) {
            throw refused("INTERVAL_OVERLAP", "同一自然键的历史区间重叠或有多条开放区间");
        }
        if (count(
                        scope,
                        ds,
                        new Sql()
                                .add(
                                        "SELECT COUNT(*) FROM ("
                                                + key
                                                + ") history_rows WHERE previous_rows>0 AND"
                                                + " last_end<begins"))
                > 0) {
            throw refused("INTERVAL_GAP", "连续历史中存在空档，请先补齐有效期");
        }
    }

    private long count(Scope scope, Dataset ds, Sql sql) {
        if (Thread.currentThread().isInterrupted()) {
            throw refused("CANCELLED", "校验已取消");
        }
        var rows =
                executor.scoped(
                        scope.tenant(),
                        io.staffos.query.exec.QueryScheduler.Kind.RELATION,
                        ds.dataSource(),
                        sql.text(),
                        sql.params(),
                        Duration.ofSeconds(15),
                        1,
                        false);
        if (rows.rows().size() != 1
                || rows.rows().getFirst().size() != 1
                || !(rows.rows().getFirst().values().iterator().next() instanceof Number value)) {
            throw refused("CHECK_FAILED", "校验未完成");
        }
        return value.longValue();
    }
}

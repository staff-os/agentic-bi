package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.RelationBinding;
import io.staffos.query.compile.RelationIntegrity;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.result.QualityLookup;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.Mode;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 业务路径的权限、冻结批次、数据验证与执行校验。任何客户端引用都按当前目录重新解析。 */
@Component
public class OntologyPaths {
    private final JdbcClient db;
    private final FrozenSources sources;
    private final PermissionEngine permissions;
    private final RelationIntegrity integrity;
    private final SemanticRepository semantics;

    public OntologyPaths(
            JdbcClient db,
            FrozenSources sources,
            PermissionEngine permissions,
            QueryExecutor executor,
            SemanticRepository semantics) {
        this.db = db;
        this.sources = sources;
        this.permissions = permissions;
        this.semantics = semantics;
        this.integrity = new RelationIntegrity(executor, permissions);
    }

    public static BiException invalid(String reason, String message) {
        return new BiException(ErrorCode.INVALID_QUERY, message, Map.of("reason", reason));
    }

    public static boolean fits(SemanticModel model, OntologyAsset a, List<String> limit) {
        if (limit.isEmpty()) {
            return true;
        }
        if (a.dataset() != null && !limit.contains(a.dataset())) {
            return false;
        }
        return a.references().stream()
                .allMatch(r ->
                        model.ontologyAsset(r.id())
                                .filter(target -> fits(model, target, limit))
                                .isPresent());
    }

    public static OntologyAsset resolve(
            SemanticModel model, Scope scope, Ref ref, List<String> limit) {
        if (ref == null || ref.id() == null) {
            throw hidden();
        }
        return model.ontologyAsset(ref.id())
                .filter(a -> a.revision() == ref.revision() && a.kind() == ref.kind())
                .filter(a -> fits(model, a, limit) && OntologyCatalog.visible(model, scope, a))
                .orElseThrow(OntologyPaths::hidden);
    }

    public static BiException hidden() {
        return new BiException(ErrorCode.NOT_FOUND, "对象或路径已失效，请重新选择");
    }

    static Ref ref(OntologyAsset a) {
        return new Ref(a.kind(), a.id(), a.revision());
    }

    public static String observed(OntologyAsset a, @Nullable String value) {
        var r = a.relation();
        if (r == null || r.timeBinding().mode() != Mode.AS_OF) {
            return "-";
        }
        if (value == null || value.isBlank() || value.length() > 40) {
            throw invalid("TIME_ROLE_REQUIRED", "请先声明本次归属的观察时点");
        }
        return value;
    }

    /** 仅保存依赖标识和元数据摘要。授权范围以每次使用时的当前权限为准。 */
    public String binding(SemanticModel model, Scope scope, OntologyAsset a, boolean requireBatch) {
        List<String> inputs = new ArrayList<>();
        add(inputs, new HashSet<>(), model, scope, a, requireBatch);
        return Hashing.sha256(String.join("|", inputs));
    }

    private void add(
            List<String> inputs,
            Set<String> seen,
            SemanticModel model,
            Scope scope,
            OntologyAsset a,
            boolean requireBatch) {
        if (!seen.add(a.id())) {
            return;
        }
        inputs.add(a.toString());
        if (a.dataset() != null) {
            var ds = model.dataset(a.dataset()).orElseThrow(OntologyPaths::hidden);
            inputs.add(QualityLookup.binding(ds));
            if (requireBatch) {
                inputs.add(
                        sources.find(scope, ds)
                                .orElseThrow(() -> invalid("SOURCE_NOT_FROZEN", "该数据源没有可靠冻结批次"))
                                .reference());
            }
            for (var field : ds.fields()) {
                if (field.dimension() != null) {
                    inputs.add(
                            model.dimension(field.dimension()).map(Object::toString).orElse("-"));
                }
            }
        }
        for (String key : a.metricRefs()) {
            var metric = model.metric(key).orElseThrow(OntologyPaths::hidden);
            inputs.add(metric.toString());
            inputs.add(
                    model.caliber(metric.defaultCaliber())
                            .orElseThrow(OntologyPaths::hidden)
                            .toString());
        }
        for (var r : a.references()) {
            add(inputs, seen, model, scope, resolve(model, scope, r, List.of()), requireBatch);
        }
    }

    public void validateData(
            SemanticModel model, Scope scope, OntologyAsset asset, @Nullable String asOf) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "全量校验必须由租户管理员发起");
        }
        String before = binding(model, scope, asset, true);
        if (asset.relation() == null) {
            integrity.identity(model, scope, asset);
        } else {
            var binding = RelationBinding.resolve(model, scope, permissions, asset, asOf);
            integrity.relation(model, scope, binding);
        }
        if (!before.equals(binding(model, scope, asset, true))) {
            throw changed();
        }
    }

    public void requireCertified(
            SemanticModel model, Scope scope, OntologyAsset asset, @Nullable String asOf) {
        var now = binding(model, scope, asset, true);
        var row =
                db.sql(
                                """
                                SELECT c.binding_ref FROM ontology_certificate c JOIN ontology_release r
                                  ON c.tenant=r.tenant AND c.bundle_id=r.id
                                WHERE c.tenant=? AND c.id=? AND c.rev=? AND c.observed=? AND c.valid_until>?
                                  AND r.state='PUBLISHED'
                                """)
                        .params(
                                scope.tenant(),
                                asset.id(),
                                asset.revision(),
                                observed(asset, asOf),
                                Timestamp.from(Instant.now()))
                        .query(String.class)
                        .optional();
        if (row.isEmpty() || !now.equals(row.get())) {
            throw invalid("EVIDENCE_STALE", "此路径尚无当前批次的有效验证，请由管理员重新核验");
        }
    }

    public void current(Scope scope, long version, String access) {
        if (semantics.current(scope).version() != version
                || !permissions.fingerprint(semantics.current(scope), scope).equals(access)) {
            throw changed();
        }
    }

    public static BiException changed() {
        return new BiException(ErrorCode.CONFLICT, "目录、批次或权限已变化，请重新确认");
    }

    /** 每个事实只允许一个当前版本的归属路径。验证通过后再组合临时模型。 */
    public HistoricalProjection project(
            SemanticModel model,
            Scope scope,
            List<OntologyAsset> objects,
            List<Ref> relations,
            List<String> datasets,
            String group,
            @Nullable String asOf) {
        return HistoricalProjection.compose(
                this,
                permissions,
                model.forTenant(scope.tenant()),
                scope,
                objects,
                relations,
                datasets,
                group,
                asOf);
    }

    public RelationBinding bind(
            SemanticModel model, Scope scope, OntologyAsset relation, @Nullable String at) {
        var binding = RelationBinding.resolve(model, scope, permissions, relation, at);
        var from = binding.sourceObject().profile();
        var to = binding.targetObject().profile();
        var time = Objects.requireNonNull(relation.relation()).timeBinding();
        if (from == null || to == null || !from.namespace().equals(to.namespace())) {
            throw invalid("GRAIN_MISMATCH", "请确认两端的身份编码体系一致");
        }
        if (time.zone() != null
                && (!from.zone().equals(time.zone()) || !to.zone().equals(time.zone()))) {
            throw invalid("TIME_ROLE_REQUIRED", "事实、历史和关系的时区不一致");
        }
        if (!from.calendar().equals(to.calendar())) {
            throw invalid("GRAIN_MISMATCH", "两端的日历不同");
        }
        return binding;
    }

    static boolean allowed(SemanticModel model, Scope scope, OntologyAsset a, String dimension) {
        if (a.dataset() == null) {
            return false;
        }
        var ds = model.dataset(a.dataset()).orElseThrow();
        var f = ds.fieldForDimension(dimension).orElse(null);
        if (f == null || !OntologyCatalog.fieldVisible(model, f, scope)) {
            return false;
        }
        if (model.dimension(dimension)
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .isEmpty()) {
            return false;
        }
        return a.identityFields().contains(f.key())
                || a.properties().stream().anyMatch(p -> p.field().equals(f.key()));
    }
}

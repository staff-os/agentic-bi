package io.staffos.app.intelligence;

import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.graph.AssetDependencySource.Asset;
import io.staffos.metrics.MetricService;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.graph.GraphRef;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/** 预览与试编译都从当前权限和已保存版本重建，不接受客户端传入的语义查询。 */
@Service
public class ImpactService {
    private final SharedSemantics semantics;
    private final GraphProjector projector;
    private final GraphSyncJob sync;
    private final PermissionEngine permissions;
    private final ModelingService modeling;
    private final MetricService metrics;
    private final QueryService queries;

    public ImpactService(
            SharedSemantics semantics,
            GraphProjector projector,
            GraphSyncJob sync,
            PermissionEngine permissions,
            ModelingService modeling,
            MetricService metrics,
            QueryService queries) {
        this.semantics = semantics;
        this.projector = projector;
        this.sync = sync;
        this.permissions = permissions;
        this.modeling = modeling;
        this.metrics = metrics;
        this.queries = queries;
    }

    public record ImpactTarget(
            @NotBlank @Pattern(regexp = "field|dataset|metric") String type,
            @NotBlank @Size(max = 160) String key,
            @Min(0) @Max(2147483647) long version) {}

    public record ImpactItem(String id, String kind, String key, String name, List<String> paths) {}

    public record ImpactNode(String id, String kind, String name) {}

    public record ImpactNetwork(List<ImpactNode> nodes, List<List<String>> routes) {}

    public record ImpactPreview(
            String previewId,
            String engine,
            String reason,
            long modelVersion,
            long checkedAt,
            boolean complete,
            List<ImpactItem> items,
            ImpactNetwork currentGraph,
            ImpactNetwork draftGraph,
            String focusId) {}

    public record ImpactValidation(
            @NotNull @Valid ImpactTarget target,
            @NotBlank String previewId,
            @NotEmpty @Size(max = 100) List<@NotBlank String> ids) {}

    public record ImpactResult(String id, String state, String detail) {}

    private record Plan(
            ImpactPreview preview,
            ImpactGraph before,
            ImpactGraph after,
            ImpactPaths oldPaths,
            ImpactPaths newPaths,
            Map<String, GraphRef> refs) {}

    public ImpactPreview preview(Scope scope, ImpactTarget target) {
        return plan(scope, target, true).preview();
    }

    private Plan plan(Scope scope, ImpactTarget target, boolean capture) {
        var view = semantics.view();
        var before = projector.project(scope.tenant(), view);
        var after = before;
        Set<GraphRef> roots = new HashSet<>();
        var root = new GraphRef(target.type(), target.key());
        var oldPaths = new ImpactPaths(before, scope, permissions);
        String stamp = "";
        if (target.version() == 0
                && !(target.type().equals("dataset") && !before.datasets.contains(target.key()))) {
            if (!oldPaths.visible(root)) {
                throw missing();
            }
            roots.add(root);
        } else if (target.type().equals("metric")) {
            if (before.model.metric(target.key()).isPresent() && !oldPaths.visible(root)) {
                throw missing();
            }
            var candidate =
                    metrics.impactCandidate(
                            scope, before.model, target.key(), (int) target.version());
            after =
                    GraphProjector.build(
                            candidate,
                            before.specs,
                            before.datasets,
                            List.copyOf(before.assets.values()));
            if (!new ImpactPaths(after, scope, permissions).visible(root)) {
                throw missing();
            }
            roots.add(root);
            stamp =
                    candidate
                            .caliber(target.key() + "@v" + target.version())
                            .orElseThrow()
                            .toString();
        } else if (target.type().equals("dataset")) {
            var draft = modeling.get(scope.tenant(), target.key());
            if (draft.version() != target.version()) {
                throw conflict();
            }
            if (!SemanticSearch.visible(before.model, draft.draft().domain(), scope)) {
                throw missing();
            }
            var candidate =
                    modeling.impactCandidate(scope, before.model, target.key(), target.version());
            var specs = new HashMap<>(before.specs);
            DatasetSpec previous = specs.put(target.key(), draft.draft());
            var allowed = new HashSet<>(before.datasets);
            allowed.add(target.key());
            after =
                    GraphProjector.build(
                            candidate, specs, allowed, List.copyOf(before.assets.values()));
            changed(previous, draft.draft(), roots);
            stamp = draft.draft().toString();
        } else {
            throw new BiException(ErrorCode.INVALID_REQUEST, "字段查询不指定版本");
        }
        var read = sync.read(scope.tenant(), before, roots);
        oldPaths.collect(roots, read.incoming(), capture);
        ImpactPaths newPaths = oldPaths;
        if (before != after) {
            newPaths = new ImpactPaths(after, scope, permissions);
            newPaths.collect(roots, after.incoming, capture);
        }
        Map<GraphRef, Set<String>> combined = new TreeMap<>();
        oldPaths.paths().forEach((ref, paths) -> combined.put(ref, new HashSet<>(paths)));
        newPaths.paths()
                .forEach((ref, paths) ->
                        combined.computeIfAbsent(ref, k -> new HashSet<>()).addAll(paths));
        var items = new ArrayList<ImpactItem>();
        Map<String, GraphRef> refs = new HashMap<>();
        for (var entry : combined.entrySet()) {
            var ref = entry.getKey();
            if (ref.equals(root) && ref.type().equals("metric")) {
                continue;
            }
            refs.put(ref.id(), ref);
            items.add(
                    new ImpactItem(
                            ref.id(),
                            ref.type(),
                            ref.key(),
                            after.labels.getOrDefault(ref, before.labels.get(ref)),
                            entry.getValue().stream().sorted().toList()));
        }
        String token =
                Hashing.sha256(
                        scope.tenant()
                                + "|"
                                + scope.userId()
                                + "|"
                                + permissions.fingerprint(before.model, scope)
                                + "|"
                                + view.revision()
                                + "|"
                                + before.digest
                                + "|"
                                + target
                                + "|"
                                + stamp
                                + "|"
                                + items);
        if (semantics.view().revision() != view.revision()) {
            throw conflict();
        }
        var preview =
                new ImpactPreview(
                        token,
                        read.engine(),
                        read.reason(),
                        before.model.version(),
                        System.currentTimeMillis(),
                        !oldPaths.incomplete() && !newPaths.incomplete() && read.reason().isBlank(),
                        List.copyOf(items),
                        oldPaths.network(),
                        before != after ? newPaths.network() : null,
                        root.id());
        return new Plan(preview, before, after, oldPaths, newPaths, refs);
    }

    private static void changed(DatasetSpec old, DatasetSpec draft, Set<GraphRef> roots) {
        String key = draft.key();
        if (old == null
                || !old.base().equals(draft.base())
                || !old.joins().equals(draft.joins())
                || !old.segments().equals(draft.segments())
                || !Objects.equals(old.grain(), draft.grain())
                || !old.domain().equals(draft.domain())
                || !old.dataSource().equals(draft.dataSource())
                || !Objects.equals(old.timeField(), draft.timeField())) {
            roots.add(new GraphRef("dataset", key));
            return;
        }
        for (var spec : List.of(old, draft)) {
            for (var field : spec.fields()) {
                if (!old.field(field.key()).equals(draft.field(field.key()))) {
                    roots.add(GraphRef.field(key, field.key()));
                }
            }
            for (var m : spec.metrics()) {
                if (!old.metric(m.key()).equals(draft.metric(m.key()))) {
                    roots.add(new GraphRef("metric", m.key()));
                }
            }
            for (var dim : spec.dimensions()) {
                if (!old.dimension(dim.key()).equals(draft.dimension(dim.key()))) {
                    spec.fields().stream()
                            .filter(f -> dim.key().equals(f.dimension()))
                            .forEach(f -> roots.add(GraphRef.field(key, f.key())));
                }
            }
        }
    }

    public List<ImpactResult> validate(Scope scope, ImpactValidation request) {
        Plan plan = plan(scope, request.target(), false);
        if (!plan.preview().previewId().equals(request.previewId())) {
            throw conflict();
        }
        return request.ids().stream()
                .distinct()
                .map(id -> {
                    var ref = plan.refs().get(id);
                    if (ref == null) {
                        throw missing();
                    }
                    Asset asset = plan.before().assets.get(ref);
                    if (asset != null
                            && (ref.type().equals("schedule")
                                    || ref.type().equals("subscription")
                                    || ref.type().equals("alert")
                                            && !scope.userId().equals(asset.owner()))) {
                        return new ImpactResult(id, "REVIEW", "需所有者复核运行权限及动态参数");
                    }
                    List<SemanticQuery> checks = new ArrayList<>();
                    if (asset == null) {
                        checks.add(
                                new SemanticQuery(
                                        "semq/v1",
                                        null,
                                        List.of(SemanticQuery.MetricRef.of(ref.key())),
                                        List.of(),
                                        List.of(),
                                        null,
                                        null,
                                        null,
                                        List.of(),
                                        null,
                                        null));
                    } else {
                        for (var b : asset.bindings()) {
                            if (b.id().isEmpty()
                                    || plan.oldPaths().widgets(ref).contains(b.id())
                                    || plan.newPaths().widgets(ref).contains(b.id())) {
                                checks.add(b.query());
                            }
                        }
                    }
                    if (checks.isEmpty()) {
                        return new ImpactResult(id, "REVIEW", "缺少可试编译的固定查询");
                    }
                    return compare(scope, plan, ref, checks);
                })
                .toList();
    }

    private ImpactResult compare(Scope scope, Plan plan, GraphRef ref, List<SemanticQuery> checks) {
        String id = ref.id();
        boolean existing = false;
        for (var q : checks) {
            boolean old = compiles(q, plan.before().model, scope);
            boolean next = compiles(q, plan.after().model, scope);
            if (q.metrics().stream()
                    .anyMatch(m ->
                            m.caliber() == null
                                    && plan.before()
                                            .model
                                            .userMemory(scope.userId())
                                            .personalCalibers()
                                            .containsKey(m.metric()))) {
                return new ImpactResult(id, "REVIEW", "当前账号设有个人口径，需复核实际使用版本");
            }
            if (!old
                    && next
                    && ref.type().equals("metric")
                    && plan.before().model.metric(ref.key()).isEmpty()) {
                return new ImpactResult(id, "OK", "新指标试编译通过，未执行取数");
            }
            if (!next && old) {
                return new ImpactResult(id, "REGRESSION", "新版本编译失败，请检查字段、维度或权限");
            }
            if (!old) {
                existing = true;
            }
        }
        return existing
                ? new ImpactResult(id, "EXISTING", "原版本已无法编译，需复核")
                : new ImpactResult(id, "OK", "试编译通过，未执行取数");
    }

    private boolean compiles(SemanticQuery q, SemanticModel model, Scope scope) {
        try {
            queries.compile(q, model, scope);
            return true;
        } catch (BiException | IllegalArgumentException | java.util.NoSuchElementException ex) {
            return false;
        }
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "预览已失效，请刷新后重试");
    }

    private static BiException missing() {
        return new BiException(ErrorCode.NOT_FOUND, "对象不存在或不可见");
    }
}

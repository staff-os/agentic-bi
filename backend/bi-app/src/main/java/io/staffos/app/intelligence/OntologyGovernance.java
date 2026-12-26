package io.staffos.app.intelligence;

import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.OntologyValidator;
import io.staffos.semantic.service.SemanticModelException;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 一份草稿对应一个发布包。每次保存生成内容修订，每次流转递增并发版本。 */
@Service
public class OntologyGovernance {
    public enum State {
        DRAFT,
        REVIEWABLE,
        SUBMITTED,
        APPROVED,
        REJECTED,
        PUBLISHED
    }

    public record OntologyEdit(@Nullable Long expectedRev, OntologyAsset definition) {}

    public record OntologyChange(long expectedRev, @Nullable Boolean approved) {}

    public record OntologyDraft(
            String id,
            long rev,
            OntologyAsset definition,
            State state,
            String author,
            boolean canReview) {}

    private record Head(
            long rev,
            OntologyAsset asset,
            State state,
            String author,
            @Nullable String submitted,
            @Nullable String reviewed,
            @Nullable Long validated) {
        State effective(SemanticModel model) {
            if ((state == State.REVIEWABLE || state == State.SUBMITTED || state == State.APPROVED)
                    && (validated == null || validated.longValue() != model.version())) {
                return State.DRAFT;
            }
            return state;
        }

        boolean independent(String user) {
            return !author.equals(user) && !user.equals(submitted);
        }

        OntologyDraft view(Scope scope, SemanticModel model) {
            return new OntologyDraft(
                    asset.id(), rev, asset, effective(model), author, independent(scope.userId()));
        }
    }

    private static final String HEAD =
            """
            SELECT a.lock_version, a.state, a.submitted_by, a.reviewed_by, a.validated_version,
                   r.author, r.definition_json
              FROM ontology_asset a JOIN ontology_revision r
                ON a.tenant=r.tenant AND a.id=r.id AND a.head_rev=r.rev
             WHERE a.tenant=?
            """;

    private final SharedSemantics semantics;
    private final JdbcClient jdbc;
    private final JsonMapper json;

    public OntologyGovernance(SharedSemantics semantics, JdbcClient jdbc, JsonMapper json) {
        this.semantics = semantics;
        this.jdbc = jdbc;
        this.json = json;
    }

    private SemanticModel model(Scope scope) {
        OntologyCatalog.requireAccess(scope);
        semantics.refresh();
        return semantics.current(scope);
    }

    public OntologyCatalog catalog(Scope scope) {
        SemanticModel m = model(scope);
        var assets =
                m.ontologyAssets().stream()
                        .filter(a -> OntologyCatalog.visible(m, scope, a))
                        .toList();
        var drafts =
                load(scope, null).stream()
                        .filter(h -> OntologyCatalog.visible(m, scope, h.asset()))
                        .map(h -> h.view(scope, m))
                        .toList();
        return new OntologyCatalog(assets, drafts, OntologyCatalog.datasets(m, scope));
    }

    /** 默认只读生效定义。历史修订也要按当前授权重新检查所有依赖。 */
    public OntologyAsset asset(Scope scope, String id, @Nullable Long rev) {
        SemanticModel m = model(scope);
        var definition =
                rev == null
                        ? m.ontologyAsset(id)
                        : jdbc.sql(
                                        "SELECT definition_json FROM ontology_revision WHERE"
                                                + " tenant=? AND id=? AND rev=?")
                                .params(scope.tenant(), id, rev)
                                .query((rs, n) ->
                                        json.readValue(rs.getString(1), OntologyAsset.class))
                                .optional();
        return definition
                .filter(a -> OntologyCatalog.visible(m, scope, a))
                .orElseThrow(OntologyGovernance::missing);
    }

    private List<Head> load(Scope scope, @Nullable String id) {
        var query =
                jdbc.sql(HEAD + (id == null ? " ORDER BY a.kind,a.asset_key" : " AND a.id=?"))
                        .param(scope.tenant());
        if (id != null) {
            query.param(id);
        }
        return query.query((rs, n) ->
                        new Head(
                                rs.getLong("lock_version"),
                                json.readValue(
                                        rs.getString("definition_json"), OntologyAsset.class),
                                State.valueOf(rs.getString("state")),
                                rs.getString("author"),
                                rs.getString("submitted_by"),
                                rs.getString("reviewed_by"),
                                rs.getObject("validated_version", Long.class)))
                .list();
    }

    private Head current(Scope scope, SemanticModel m, String id, @Nullable Long expected) {
        var h =
                load(scope, id).stream()
                        .filter(row -> OntologyCatalog.visible(m, scope, row.asset()))
                        .findFirst()
                        .orElseThrow(OntologyGovernance::missing);
        if (expected == null || expected.longValue() != h.rev()) {
            throw conflict();
        }
        return h;
    }

    OntologyDraft draft(Scope scope, String id, long rev) {
        var m = model(scope);
        return current(scope, m, id, rev).view(scope, m);
    }

    @Transactional
    public OntologyDraft save(Scope scope, @Nullable String id, OntologyEdit edit) {
        var m = model(scope);
        var old = id == null ? null : current(scope, m, id, edit.expectedRev());
        if (old != null
                && (old.effective(m) == State.SUBMITTED || old.effective(m) == State.APPROVED)) {
            throw conflict();
        }
        if (edit.definition() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "缺少业务定义");
        }
        var a =
                edit.definition()
                        .withIdentity(
                                old == null ? UUID.randomUUID().toString() : old.asset().id(),
                                old == null ? 1 : old.asset().revision() + 1);
        // 入库前拒绝非法绑定。后续校验还会检查旧定义的下游引用。
        if (!OntologyCatalog.visible(m, scope, a)) {
            throw missing();
        }
        OntologyValidator.validate(a, m);
        if (old == null) {
            try {
                jdbc.sql(
                                """
                                INSERT INTO ontology_asset (tenant,id,kind,asset_key,lock_version,head_rev,state)
                                VALUES (?,?,?,?,1,1,'DRAFT')
                                """)
                        .params(scope.tenant(), a.id(), a.kind().name(), a.key())
                        .update();
            } catch (DuplicateKeyException ex) {
                throw new BiException(ErrorCode.CONFLICT, "该类型的标识已使用，请更换标识");
            }
        } else {
            if (!a.key().equals(old.asset().key()) || a.kind() != old.asset().kind()) {
                throw new BiException(ErrorCode.INVALID_REQUEST, "已保存定义的标识和类型不能更改");
            }
            checkChanged(
                    jdbc.sql(
                                    """
                                    UPDATE ontology_asset SET lock_version=lock_version+1,head_rev=?,state='DRAFT',
                                    submitted_by=NULL,reviewed_by=NULL,validated_version=NULL
                                    WHERE tenant=? AND id=? AND lock_version=?
                                    """)
                            .params(a.revision(), scope.tenant(), a.id(), old.rev())
                            .update());
        }
        jdbc.sql(
                        """
                        INSERT INTO ontology_revision (tenant,id,rev,author,definition_json) VALUES (?,?,?,?,?)
                        """)
                .params(
                        scope.tenant(),
                        a.id(),
                        a.revision(),
                        scope.userId(),
                        json.writeValueAsString(a))
                .update();
        index(scope, a, m);
        return recorded(
                scope,
                m,
                new Head(
                        old == null ? 1 : old.rev() + 1,
                        a,
                        State.DRAFT,
                        scope.userId(),
                        null,
                        null,
                        null));
    }

    @Transactional
    public OntologyDraft transition(Scope scope, String id, OntologyChange change, State target) {
        var m = model(scope);
        var h = current(scope, m, id, change.expectedRev());
        var from = h.effective(m);
        boolean allowed =
                switch (target) {
                    case REVIEWABLE -> from == State.DRAFT || from == State.REJECTED;
                    case SUBMITTED -> from == State.REVIEWABLE;
                    case APPROVED, REJECTED -> from == State.SUBMITTED;
                    case PUBLISHED -> from == State.APPROVED;
                    default -> false;
                };
        if (!allowed) {
            throw conflict();
        }
        String user = scope.userId();
        if ((target == State.APPROVED || target == State.REJECTED) && !h.independent(user)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "请由其他管理员审批自己的提交");
        }
        var a = h.asset();
        if (target != State.REJECTED) {
            OntologyValidator.validate(a, m);
            if (m.ontologyAssets().stream()
                    .flatMap(x -> x.references().stream())
                    .anyMatch(r -> r.id().equals(a.id()) && r.revision() != a.revision())) {
                throw new BiException(ErrorCode.CONFLICT, "已有生效定义引用旧版，请先处理依赖");
            }
        }
        String submitted =
                target == State.REVIEWABLE
                        ? null
                        : target == State.SUBMITTED ? user : h.submitted();
        String reviewed =
                target == State.APPROVED || target == State.REJECTED
                        ? user
                        : target == State.PUBLISHED ? h.reviewed() : null;
        checkChanged(
                jdbc.sql(
                                """
                                UPDATE ontology_asset SET lock_version=lock_version+1,state=?,submitted_by=?,
                                    reviewed_by=?,validated_version=?,active_rev=CASE WHEN ?='PUBLISHED' THEN head_rev ELSE active_rev END
                                WHERE tenant=? AND id=? AND lock_version=?
                                """)
                        .params(
                                target.name(),
                                submitted,
                                reviewed,
                                m.version(),
                                target.name(),
                                scope.tenant(),
                                id,
                                h.rev())
                        .update());
        if (target == State.PUBLISHED) {
            publish(scope, h, m);
        }
        return recorded(
                scope,
                m,
                new Head(h.rev() + 1, a, target, h.author(), submitted, reviewed, m.version()));
    }

    private void publish(Scope scope, Head h, SemanticModel m) {
        if (h.reviewed() == null || !h.independent(h.reviewed())) {
            throw conflict();
        }
        try {
            semantics.update(builder -> {
                // 更新仓库会先刷新远端快照，发布必须仍基于本次审批看到的版本。
                if (semantics.current(scope).version() != m.version()) {
                    throw conflict();
                }
                return builder.putOntologyAsset(h.asset(), scope.tenant());
            });
        } catch (SemanticModelException | IllegalArgumentException ex) {
            throw conflict();
        }
    }

    /** 原样复制历史内容到新草稿，原审批及生效版本不随之恢复。 */
    @Transactional
    public OntologyDraft restore(Scope scope, String id, long expectedRev, long sourceRev) {
        var source = asset(scope, id, sourceRev);
        return save(scope, id, new OntologyEdit(expectedRev, source));
    }

    /** 只由发布包在外层事务中调用，所有引用版本与快照共同提交。 */
    long install(
            Scope scope,
            long baseVersion,
            List<OntologyBundles.Member> members,
            String submitter,
            String reviewer) {
        var m = model(scope);
        if (m.version() != baseVersion || reviewer.equals(submitter)) {
            throw conflict();
        }
        var ordered =
                members.stream()
                        .sorted(java.util.Comparator.comparing(x -> x.asset().id()))
                        .toList();
        for (var member : ordered) {
            var a = member.asset();
            var head = current(scope, m, a.id(), member.lockVersion());
            if (head.author().equals(reviewer) && head.state() != State.PUBLISHED) {
                throw conflict();
            }
            boolean changed = member.rebound();
            if (changed) {
                if (a.revision() != head.asset().revision() + 1) {
                    throw conflict();
                }
                jdbc.sql(
                                """
                                INSERT INTO ontology_revision (tenant,id,rev,author,definition_json) VALUES (?,?,?,?,?)
                                """)
                        .params(
                                scope.tenant(),
                                a.id(),
                                a.revision(),
                                submitter,
                                json.writeValueAsString(a))
                        .update();
                index(scope, a, m);
            } else if (!head.asset().equals(a)) {
                throw conflict();
            }
            checkChanged(
                    jdbc.sql(
                                    """
                                    UPDATE ontology_asset SET lock_version=lock_version+1,head_rev=?,active_rev=?,state='PUBLISHED',
                                     validated_version=?,submitted_by=?,reviewed_by=?
                                    WHERE tenant=? AND id=? AND lock_version=?
                                    """)
                            .params(
                                    a.revision(),
                                    a.revision(),
                                    baseVersion,
                                    submitter,
                                    reviewer,
                                    scope.tenant(),
                                    a.id(),
                                    head.rev())
                            .update());
            recorded(
                    scope,
                    m,
                    new Head(
                            head.rev() + 1,
                            a,
                            State.PUBLISHED,
                            changed ? submitter : head.author(),
                            submitter,
                            reviewer,
                            baseVersion));
        }
        try {
            return semantics
                    .update(b -> {
                        if (semantics.current(scope).version() != baseVersion) {
                            throw conflict();
                        }
                        for (var member : ordered) {
                            var a = member.asset();
                            if (!m.ontologyAsset(a.id()).filter(a::equals).isPresent()) {
                                b.putOntologyAsset(a, scope.tenant());
                            }
                        }
                        return b;
                    })
                    .version();
        } catch (SemanticModelException | IllegalArgumentException e) {
            throw conflict();
        }
    }

    private void index(Scope scope, OntologyAsset a, SemanticModel model) {
        if (a.dataset() != null) {
            edge(
                    scope,
                    a,
                    "DATASET",
                    0,
                    "DATASET",
                    a.dataset(),
                    io.staffos.query.result.QualityLookup.binding(
                            model.dataset(a.dataset()).orElseThrow()));
        }
        int index = 0;
        for (var ref : a.references()) {
            edge(
                    scope,
                    a,
                    a.kind() == OntologyAsset.Kind.RELATION ? "ENDPOINT" : "SUBJECT",
                    index++,
                    ref.kind().name(),
                    ref.id(),
                    Long.toString(ref.revision()));
        }
        index = 0;
        for (String metric : a.metricRefs()) {
            edge(
                    scope,
                    a,
                    "METRIC",
                    index++,
                    "METRIC",
                    metric,
                    model.metric(metric).orElseThrow().defaultCaliber());
        }
    }

    private void edge(
            Scope scope,
            OntologyAsset a,
            String role,
            int index,
            String kind,
            String key,
            String version) {
        jdbc.sql(
                        """
                        INSERT INTO ontology_edge (tenant,id,rev,role,position_index,target_kind,target_id,target_rev)
                        VALUES(?,?,?,?,?,?,?,?)
                        """)
                .params(scope.tenant(), a.id(), a.revision(), role, index, kind, key, version)
                .update();
    }

    private OntologyDraft recorded(Scope scope, SemanticModel m, Head h) {
        jdbc.sql(
                        """
                        INSERT INTO ontology_transition (tenant,id,lock_version,rev,state,actor,catalog_version)
                        VALUES (?,?,?,?,?,?,?)
                        """)
                .params(
                        scope.tenant(),
                        h.asset().id(),
                        h.rev(),
                        h.asset().revision(),
                        h.state().name(),
                        scope.userId(),
                        h.validated())
                .update();
        return h.view(scope, m);
    }

    private static void checkChanged(int count) {
        if (count != 1) {
            throw conflict();
        }
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "定义状态或目录版本已变化，请刷新后重新校验");
    }

    private static BiException missing() {
        return new BiException(ErrorCode.NOT_FOUND, "定义不存在或不可用");
    }
}

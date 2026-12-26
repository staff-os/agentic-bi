package io.staffos.app.intelligence;

import io.staffos.app.intelligence.OntologyGovernance.OntologyDraft;
import io.staffos.app.intelligence.OntologyGovernance.State;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.OntologyRelation;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.OntologyValidator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** 一个包中显式选择全部依赖。引用更新只作用于包内定义，并产生新的内容修订。 */
@Component
public class OntologyBundles {
    public record Pin(String id, long expectedRev) {}

    public record Manifest(List<Pin> members, boolean refreshReferences) {
        public Manifest {
            members = io.staffos.common.Copies.list(members);
        }
    }

    public record Member(
            OntologyAsset asset,
            long lockVersion,
            boolean rebound,
            String author,
            boolean previouslyPublished) {}

    public record CandidateModel(SemanticModel before, SemanticModel after, List<Member> members) {
        public boolean independent(String reviewer) {
            return members.stream()
                    .noneMatch(m -> !m.previouslyPublished() && m.author().equals(reviewer));
        }
    }

    private final OntologyGovernance governance;
    private final io.staffos.app.store.SharedSemantics semantics;

    public OntologyBundles(
            OntologyGovernance governance, io.staffos.app.store.SharedSemantics semantics) {
        this.governance = governance;
        this.semantics = semantics;
    }

    public CandidateModel prepare(Scope scope, Manifest manifest) {
        OntologyCatalog.requireAccess(scope);
        if (manifest == null || manifest.members().isEmpty() || manifest.members().size() > 32) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择一至三十二个定义修订");
        }
        semantics.refresh();
        var before = semantics.current(scope);
        var ids = new HashSet<String>();
        var selected = new ArrayList<OntologyDraft>();
        for (var pin : manifest.members()) {
            if (pin.id() == null || !ids.add(pin.id())) {
                throw new BiException(ErrorCode.INVALID_REQUEST, "定义标识缺失或重复");
            }
            var head = governance.draft(scope, pin.id(), pin.expectedRev());
            if (head.state() == State.SUBMITTED || head.state() == State.APPROVED) {
                throw new BiException(ErrorCode.CONFLICT, "正在单独审批的定义不能同时加入发布包");
            }
            selected.add(head);
        }
        if (before.version() != semantics.current(scope).version()) {
            throw OntologyPaths.changed();
        }
        // 对象、事件、关系依次展开，避免依赖顺序改变结果。
        selected.sort(java.util.Comparator.comparing(x -> x.definition().kind()));
        var changes = new HashMap<String, OntologyAsset>();
        var members = new ArrayList<Member>();
        for (var head : selected) {
            var initial = head.definition();
            var next = manifest.refreshReferences() ? bind(initial, changes) : initial;
            changes.put(head.id(), next);
            members.add(
                    new Member(
                            next,
                            head.rev(),
                            !initial.equals(next),
                            head.author(),
                            head.state() == State.PUBLISHED));
        }
        var builder = before.toBuilder();
        for (var a : changes.values()) {
            if (before.ontologyAsset(a.id()).filter(a::equals).isEmpty()) {
                builder.putOntologyAsset(a, scope.tenant());
            }
        }
        var after = builder.build();
        for (var a : after.ontologyAssets()) {
            for (var ref : a.references()) {
                if (!after.ontologyAsset(ref.id())
                        .map(OntologyPaths::ref)
                        .filter(ref::equals)
                        .isPresent()) {
                    throw new BiException(ErrorCode.CONFLICT, "存在旧引用，请同时选择依赖定义并确认更新引用");
                }
            }
            if (changes.containsKey(a.id())) {
                OntologyValidator.validate(a, after);
                if (!OntologyCatalog.visible(after, scope, a)) {
                    throw OntologyPaths.hidden();
                }
            }
        }
        return new CandidateModel(before, after, List.copyOf(members));
    }

    private static Ref replace(Ref ref, Map<String, OntologyAsset> mapped) {
        var target = mapped.get(ref.id());
        return target == null ? ref : OntologyPaths.ref(target);
    }

    private static OntologyAsset bind(OntologyAsset a, Map<String, OntologyAsset> mapped) {
        var subjects = a.subjects().stream().map(ref -> replace(ref, mapped)).toList();
        var r = a.relation();
        var next =
                r == null
                        ? null
                        : new OntologyRelation(
                                replace(r.source(), mapped),
                                replace(r.target(), mapped),
                                r.keyPairs(),
                                r.cardinality(),
                                r.optional(),
                                r.timeBinding());
        if (subjects.equals(a.subjects()) && Objects.equals(r, next)) {
            return a;
        }
        return new OntologyAsset(
                a.id(),
                a.revision() + 1,
                a.kind(),
                a.key(),
                a.label(),
                a.domain(),
                a.stewardRef(),
                a.dataset(),
                a.identityFields(),
                a.grain(),
                a.properties(),
                a.occurredAt(),
                subjects,
                a.metricRefs(),
                next,
                a.profile());
    }
}

package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.modeling.DatabasePlanner.Candidate;
import io.staffos.modeling.DatabasePlanner.Catalog;
import io.staffos.modeling.DatabasePlanner.Proposal;
import io.staffos.modeling.DatabasePlanner.ProposedTerm;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.SemanticProtocol.Claim;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** 语义建议只能追加到受控别名集合。保留模型以外的所有规则、物理身份及度量口径。 */
final class InferredTerms {
    private final Set<String> reserved = new HashSet<>();
    private final Map<String, Set<SemanticSubject.Origin>> owners = new HashMap<>();

    InferredTerms(Catalog catalog, List<Proposal> plans, List<Claim> proposed) {
        var model = catalog.model().forTenant(catalog.scope().tenant());
        model.metrics().forEach(m -> hold(m.name(), m.synonyms()));
        model.dimensions()
                .forEach(d -> {
                    hold(d.name(), d.synonyms());
                    d.values().forEach(v -> hold(v.value(), v.aliases()));
                });
        for (var plan : plans) {
            plan.draft().metrics().forEach(m -> hold(m.name(), m.synonyms()));
            plan.draft()
                    .dimensions()
                    .forEach(d -> {
                        hold(d.name(), d.synonyms());
                        d.values().forEach(v -> hold(v.value(), v.aliases()));
                    });
        }
        for (var claim : proposed) {
            owners.computeIfAbsent(normalize(claim.alias()), ignored -> new HashSet<>())
                    .add(claim.subject().origin());
        }
    }

    private void hold(String name, List<String> synonyms) {
        reserved.add(normalize(name));
        synonyms.forEach(s -> reserved.add(normalize(s)));
    }

    private static String normalize(String value) {
        return MetricAliases.normalized(value).replace("_", "").replace("-", "");
    }

    List<Claim> unique(List<Claim> claims) {
        return claims.stream()
                .filter(c -> c.subject().consistent(c.alias()))
                .filter(c -> !reserved.contains(normalize(c.alias())))
                .filter(c -> owners.getOrDefault(normalize(c.alias()), Set.of()).size() == 1)
                .toList();
    }

    static Proposal bind(Catalog catalog, Proposal base, List<Claim> claims) {
        if (claims.isEmpty() || !"READY".equals(base.candidate().status())) {
            return base;
        }
        var draft = base.draft();
        List<ProposedTerm> accepted = new ArrayList<>();
        var metrics =
                draft.metrics().stream()
                        .map(m -> {
                            var terms =
                                    append(
                                            claims,
                                            m.key(),
                                            SemanticSubject.Kind.MEASURE,
                                            m.synonyms(),
                                            accepted);
                            if (m.synonyms().equals(terms)) {
                                return m;
                            }
                            return new MetricSpec(
                                    m.key(),
                                    m.name(),
                                    terms,
                                    m.description(),
                                    m.aggregation(),
                                    m.numerator(),
                                    m.denominator(),
                                    m.filters(),
                                    m.additivity(),
                                    m.unit(),
                                    m.format(),
                                    m.polarity(),
                                    m.fileEvidence());
                        })
                        .toList();
        var dimensions =
                draft.dimensions().stream()
                        .map(d -> {
                            var terms =
                                    append(
                                            claims,
                                            d.key(),
                                            SemanticSubject.Kind.DIMENSION,
                                            d.synonyms(),
                                            accepted);
                            return new DimensionSpec(
                                    d.key(), d.name(), terms, d.type(), d.parent(), d.values());
                        })
                        .toList();
        if (accepted.isEmpty()) {
            return base;
        }
        var suggested = draft.withMetrics(metrics).withDimensions(dimensions);
        var issues =
                SpecValidator.validate(
                        suggested,
                        null,
                        catalog.model(),
                        catalog.source().type(),
                        catalog.tables().stream().map(PlanTable::table).toList());
        if (issues.stream().anyMatch(Issue::blocking)) {
            return base;
        }
        var c = base.candidate();
        var terms = Stream.concat(c.terms().stream(), accepted.stream()).toList();
        var evidence = new ArrayList<>(c.evidence());
        evidence.add("另有 " + accepted.size() + " 个模型建议通过同列反查与重名检查。请核对业务含义，未验证的简称不应发布。");
        String signature =
                Hashing.sha256(List.of("semantic/v1", c.signature(), terms, suggested).toString());
        var candidate =
                new Candidate(
                        c.table(),
                        c.key(),
                        c.name(),
                        c.role(),
                        c.status(),
                        c.grain(),
                        c.timeField(),
                        c.metrics(),
                        c.dimensions(),
                        c.relations(),
                        terms,
                        evidence,
                        c.warnings(),
                        c.goals(),
                        signature);
        return new Proposal(candidate, suggested);
    }

    private static List<String> append(
            List<Claim> claims,
            String key,
            SemanticSubject.Kind kind,
            List<String> existing,
            List<ProposedTerm> accepted) {
        var names = new ArrayList<>(existing);
        var used = new HashSet<String>();
        existing.forEach(w -> used.add(normalize(w)));
        for (var c : claims) {
            var s = c.subject();
            if (s.kind() == kind
                    && s.key().equals(key)
                    && names.size() < 6
                    && used.add(normalize(c.alias()))) {
                names.add(c.alias());
                accepted.add(s.term(c.alias()));
            }
        }
        return List.copyOf(names);
    }

    /** 确认入口只接收服务端任务内的候选，重新验证字段、单位、权限、词义及完整签名，不向模型重复发起调用。 */
    static Proposal restore(Catalog catalog, Proposal base, Candidate selected) {
        int kept = base.candidate().terms().size();
        if (selected.terms().size() <= kept
                || selected.terms().size() - kept
                        > SemanticInference.MAX_SUBJECTS * SemanticInference.MAX_ALIASES) {
            return base;
        }
        var subjects = SemanticSubject.collect(catalog, base.draft());
        var claims = new ArrayList<Claim>();
        for (var term : selected.terms().subList(kept, selected.terms().size())) {
            var matches =
                    subjects.stream()
                            .filter(s ->
                                    s.term(term.alias()).equals(term) && s.accepts(term.alias()))
                            .toList();
            if (matches.size() != 1) {
                return base;
            }
            claims.add(new Claim(matches.getFirst(), term.alias()));
        }
        return bind(
                catalog, base, new InferredTerms(catalog, List.of(base), claims).unique(claims));
    }
}

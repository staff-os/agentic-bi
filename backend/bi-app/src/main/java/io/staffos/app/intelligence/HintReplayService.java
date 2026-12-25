package io.staffos.app.intelligence;

import io.staffos.agent.nlq.HintResolver;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.config.HintSettings;
import io.staffos.app.intelligence.HintStore.Book;
import io.staffos.app.intelligence.HintStore.Concept;
import io.staffos.app.intelligence.HintStore.HintReplay;
import io.staffos.app.intelligence.HintStore.Outcome;
import io.staffos.app.intelligence.HintStore.Proposal;
import io.staffos.app.intelligence.HintStore.Sample;
import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.Hashing;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.SemanticModel;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 用同一批正反例分别对照父版本和候选版本。只试编译，不建会话、不读业务行。 */
@Service
public class HintReplayService {
    private final Discovery discovery;
    private final QueryService queries;
    private final HintSettings settings;
    private final Clock clock;
    private final JsonMapper json;
    private final RuleBasedQuestionParser parser;

    public HintReplayService(
            Discovery discovery,
            QueryService queries,
            HintSettings settings,
            Clock clock,
            JsonMapper json) {
        this.discovery = discovery;
        this.queries = queries;
        this.settings = settings;
        this.clock = clock;
        this.json = json;
        this.parser = new RuleBasedQuestionParser(queries);
    }

    private record Label(String metric, String question, boolean positive) {}

    private static Set<Label> labels(Book book) {
        Set<Label> result = new LinkedHashSet<>();
        for (Concept c : book.concepts()) {
            if (c.enabled()) {
                c.positive().forEach(q -> result.add(new Label(c.metric(), q, true)));
                c.negative().forEach(q -> result.add(new Label(c.metric(), q, false)));
            }
        }
        return result;
    }

    String digest(String tenant, Proposal p, SharedSemantics.View view, long policy) {
        return Hashing.sha256(
                json.writeValueAsString(
                        List.of(
                                "rules-v1",
                                tenant,
                                p.id(),
                                p.base(),
                                p.candidate(),
                                view.revision(),
                                view.model().version(),
                                policy,
                                queries.today(),
                                settings.entries().stream()
                                        .filter(h -> h.tenant().equals(tenant))
                                        .toList())));
    }

    HintReplay compare(Scope scope, Proposal p, Book base, SharedSemantics.View view, long policy) {
        String digest = digest(scope.tenant(), p, view, policy);
        var prior = labels(base);
        var required = labels(p.candidate());
        Set<Label> cases = new LinkedHashSet<>(prior);
        cases.addAll(required);
        var original = new HintResolver(settings.entries(), queries);
        var left = original.withAdditional(base.hints(scope.tenant()));
        var right = original.withAdditional(p.candidate().hints(scope.tenant()));
        List<Sample> rows = new ArrayList<>();
        int before = 0;
        int after = 0;
        int regressions = 0;
        boolean passed = true;
        for (Label label : cases) {
            var old = score(label, left, view.model(), scope);
            var next = score(label, right, view.model(), scope);
            if (old.pass()) {
                before++;
            }
            if (next.pass()) {
                after++;
            }
            boolean needed = required.contains(label);
            if (needed && !next.pass()) {
                passed = false;
            }
            if (old.pass() && !next.pass()) {
                regressions++;
                // 仅恢复历史快照或明确停用时允许撤销旧词。新版本中仍有效的例题全部要通过。
                if (p.restoreFrom() == null
                        && !p.candidate().concepts().stream()
                                .anyMatch(c -> c.id().equals(p.change()) && !c.enabled())) {
                    passed = false;
                }
            }
            rows.add(
                    new Sample(
                            label.metric(), label.question(), label.positive(), needed, old, next));
        }
        if (!digest.equals(digest(scope.tenant(), p, view, policy))) {
            throw HintStore.conflict();
        }
        return new HintReplay(
                Ids.newId("run"),
                p.id(),
                scope.userId(),
                clock.instant(),
                view.revision(),
                policy,
                digest,
                before,
                after,
                regressions,
                passed,
                List.copyOf(rows));
    }

    private Outcome score(Label label, HintResolver resolver, SemanticModel model, Scope scope) {
        String q = label.question();
        try {
            var outcome =
                    discovery.replay(parser.parse(q, model, scope), q, model, scope, resolver);
            if (outcome instanceof ParseOutcome.Understood u) {
                queries.compile(u.query(), model, scope);
                boolean contains = u.frame().metrics().contains(label.metric());
                boolean ok =
                        label.positive()
                                ? u.frame().metrics().equals(List.of(label.metric()))
                                : !contains;
                return new Outcome(ok, ok ? "原解析器直接识别" : "直接回答的指标不符");
            }
            var c = (ParseOutcome.Clarify) outcome;
            String name = model.metric(label.metric()).orElseThrow().name();
            int index = -1;
            for (int i = 0; i < c.options().size(); i++) {
                if (c.options().get(i).label().equals(name)) {
                    index = i;
                    break;
                }
            }
            if (!label.positive()) {
                return new Outcome(index < 0, index < 0 ? "未推荐禁选指标" : "误推第 " + (index + 1) + " 项");
            }
            if (index < 0 || index >= 3) {
                return new Outcome(false, "目标未进前三");
            }
            var o = c.options().get(index);
            var choice = new Turn.Choice(c.kind(), c.text(), o.value(), o.label());
            var chosen =
                    parser.parse(Turn.rewrite(q, choice), model, scope, new Turn(null, choice));
            if (!(chosen instanceof ParseOutcome.Understood u)
                    || !u.frame().metrics().equals(List.of(label.metric()))) {
                return new Outcome(false, "点选后仍需澄清或指标不符");
            }
            queries.compile(u.query(), model, scope);
            return new Outcome(true, "第 " + (index + 1) + " 项，点选试编译通过");
        } catch (BiException e) {
            return new Outcome(false, "条件或权限校验未通过");
        }
    }
}

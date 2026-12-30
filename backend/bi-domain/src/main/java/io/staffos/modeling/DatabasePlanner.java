package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;

/** 同源多表建模。分析不占用标识；只有确认时才写入一份服务器重新生成的独立草稿。 */
public final class DatabasePlanner {
    private final ModelingService modeling;
    private final DataSourceService sources;
    private final SemanticRepository semantics;
    private final SemanticInference inference;

    public DatabasePlanner(
            ModelingService modeling, DataSourceService sources, SemanticRepository semantics) {
        this(modeling, sources, semantics, SemanticInference.off());
    }

    public DatabasePlanner(
            ModelingService modeling,
            DataSourceService sources,
            SemanticRepository semantics,
            SemanticInference inference) {
        this.inference = java.util.Objects.requireNonNull(inference);
        this.modeling = modeling;
        this.sources = sources;
        this.semantics = semantics;
    }

    public record ProposedTerm(String kind, String name, String alias, String basis) {}

    public record Candidate(
            String table,
            String key,
            String name,
            String role,
            String status,
            String grain,
            String timeField,
            List<String> metrics,
            List<String> dimensions,
            List<String> relations,
            List<ProposedTerm> terms,
            List<String> evidence,
            List<String> warnings,
            List<String> goals,
            String signature) {
        public Candidate {
            metrics = List.copyOf(metrics);
            dimensions = List.copyOf(dimensions);
            relations = List.copyOf(relations);
            terms = io.staffos.common.Copies.list(terms);
            evidence = List.copyOf(evidence);
            warnings = List.copyOf(warnings);
            goals = List.copyOf(goals);
        }
    }

    record Catalog(
            Scope scope,
            DataSourceRecord source,
            SemanticModel model,
            List<PlanTable> tables,
            BusinessTerms terms,
            boolean probe,
            List<String> goals,
            String stamp) {
        boolean truncated() {
            var sync = source.lastSync();
            return sync != null && sync.truncated();
        }

        List<TableMeta> lookups() {
            if (truncated()) {
                return List.of();
            }
            return tables.stream().filter(PlanTable::lookup).map(PlanTable::table).toList();
        }
    }

    record Proposal(Candidate candidate, DatasetSpec draft) {}

    /** 同一轮仅固定一次表集和字段推断。每份草稿仍重新生成、核对签名和实时关系。 */
    @FunctionalInterface
    public interface Batch {
        DatasetRecord create(Candidate candidate, Runnable beforeSave);
    }

    public Batch batch(
            Scope scope,
            String source,
            String domain,
            List<TableMeta> tables,
            boolean probe,
            List<String> goals,
            Runnable checkpoint) {
        var snapshot = catalog(scope, source, domain, tables, probe, goals, checkpoint);
        return (selection, beforeSave) -> create(snapshot, selection, checkpoint, beforeSave);
    }

    public List<Candidate> analyze(
            Scope scope,
            String dataSource,
            String domain,
            List<TableMeta> tables,
            boolean probe,
            List<String> goals,
            IntConsumer progress) {
        progress.accept(0);
        var catalog =
                catalog(scope, dataSource, domain, tables, probe, goals, () -> progress.accept(0));
        List<Proposal> drafts = new ArrayList<>();
        for (var table : catalog.tables()) {
            int completed = drafts.size();
            Runnable checkpoint = () -> progress.accept(completed);
            checkpoint.run();
            var plan = new PlanDraft(catalog, table, sources);
            var proposal = plan.prepare(checkpoint);
            var candidate = proposal.candidate();
            if ("READY".equals(candidate.status())
                    && !modeling.availableForPlan(scope, candidate.key())) {
                candidate = occupied(candidate);
            }
            drafts.add(new Proposal(candidate, proposal.draft()));
            progress.accept(drafts.size());
        }
        var checked = inference.analyze(catalog, drafts, () -> progress.accept(drafts.size()));
        List<Candidate> result =
                new ArrayList<>(checked.stream().map(Proposal::candidate).toList());
        // 任务文本只负责排序，不能改变关系、字段绑定或执行资格。
        result.sort(
                Comparator.comparing((Candidate c) -> !"READY".equals(c.status()))
                        .thenComparing(
                                Comparator.comparingInt((Candidate c) -> c.goals().size())
                                        .reversed())
                        .thenComparingInt(c -> c.warnings().size())
                        .thenComparingInt(c -> c.relations().size())
                        .thenComparing(Candidate::table));
        return List.copyOf(result);
    }

    private static Candidate occupied(Candidate c) {
        var warnings = new ArrayList<>(c.warnings());
        warnings.addFirst("该标识已占用，本次不能覆盖。请检查已有草稿或已发布数据集。");
        return new Candidate(
                c.table(),
                c.key(),
                c.name(),
                c.role(),
                "REVIEW",
                c.grain(),
                c.timeField(),
                c.metrics(),
                c.dimensions(),
                c.relations(),
                c.terms(),
                c.evidence(),
                warnings,
                c.goals(),
                c.signature());
    }

    public DatasetRecord apply(
            Scope scope,
            String dataSource,
            String domain,
            List<TableMeta> tables,
            boolean probe,
            List<String> goals,
            Candidate selected) {
        return apply(scope, dataSource, domain, tables, probe, goals, selected, () -> {});
    }

    public DatasetRecord apply(
            Scope scope,
            String dataSource,
            String domain,
            List<TableMeta> tables,
            boolean probe,
            List<String> goals,
            Candidate selected,
            Runnable beforeSave) {
        return batch(scope, dataSource, domain, tables, probe, goals, () -> {})
                .create(selected, beforeSave);
    }

    private DatasetRecord create(
            Catalog catalog, Candidate selected, Runnable checkpoint, Runnable beforeSave) {
        Scope scope = catalog.scope();
        String dataSource = catalog.source().key();
        checkpoint.run();
        var table =
                catalog.tables().stream()
                        .filter(t -> t.table().qualifiedName().equals(selected.table()))
                        .findFirst()
                        .orElseThrow(DatabasePlanner::changed);
        var proposal = new PlanDraft(catalog, table, sources).prepare(checkpoint);
        var plan = inference.reviewed(catalog, proposal, selected);
        if (!"READY".equals(plan.candidate().status()) || !plan.candidate().equals(selected)) {
            throw changed();
        }
        return modeling.insertReviewed(
                scope,
                plan.draft(),
                () -> {
                    var current = sources.get(scope.tenant(), dataSource);
                    if (!sourceRevision(current).equals(sourceRevision(catalog.source()))
                            || semantics.current(scope).version() != catalog.model().version()) {
                        throw changed();
                    }
                    beforeSave.run();
                });
    }

    private Catalog catalog(
            Scope scope,
            String dataSource,
            String domain,
            List<TableMeta> requested,
            boolean probe,
            List<String> goals,
            Runnable checkpoint) {
        var model = semantics.current(scope);
        if ((!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD))
                || model.domain(domain).isEmpty()
                || !SemanticSearch.visible(model, domain, scope)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "没有可管理的业务域");
        }
        var source = sources.get(scope.tenant(), dataSource);
        SqlDatasets.modelable(source);
        if (requested.isEmpty() || source.lastSync() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请先同步并选择来源表");
        }
        var byName =
                sources.tables(scope.tenant(), dataSource).stream()
                        .collect(Collectors.groupingBy(t -> t.name().toLowerCase(Locale.ROOT)));
        var seen = new HashSet<String>();
        List<PlanTable> plans = new ArrayList<>();
        var sorted =
                requested.stream().sorted(Comparator.comparing(TableMeta::qualifiedName)).toList();
        for (var table : sorted) {
            checkpoint.run();
            // 现有底表绑定仅存表名。跨模式同名即使只选其中一张，也不能静默绑定首个。
            var matches = byName.get(table.name().toLowerCase(Locale.ROOT));
            if (matches == null || !matches.contains(table) || !seen.add(table.qualifiedName())) {
                throw changed();
            }
            plans.add(PlanTable.inspect(scope, model, source, domain, table, matches.size() > 1));
        }
        var tasks =
                goals == null
                        ? List.<String>of()
                        : goals.stream()
                                .map(String::strip)
                                .filter(s -> !s.isBlank())
                                .distinct()
                                .sorted()
                                .toList();
        String stamp =
                Hashing.sha256(
                        List.of(
                                        scope.tenant(),
                                        scope.userId(),
                                        scope.permissionFingerprint(),
                                        domain,
                                        model.version(),
                                        sourceRevision(source),
                                        sorted,
                                        probe,
                                        tasks.stream().map(Hashing::sha256).toList())
                                .toString());
        return new Catalog(
                scope,
                source,
                model,
                List.copyOf(plans),
                new BusinessTerms(plans, model, source.type(), scope),
                probe,
                tasks,
                stamp);
    }

    private static String sourceRevision(DataSourceRecord source) {
        return List.of(
                        source.key(),
                        source.type(),
                        source.createdAt(),
                        source.version(),
                        String.valueOf(source.lastSync()))
                .toString();
    }

    private static BiException changed() {
        return new BiException(ErrorCode.CONFLICT, "候选范围、权限、来源版本或建议已变化，请重新分析");
    }
}

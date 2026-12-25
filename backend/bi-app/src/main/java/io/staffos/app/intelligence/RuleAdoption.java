package io.staffos.app.intelligence;

import io.staffos.app.store.RuleProvenanceStore;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.jdbc.CaseExpressionWriter.UnsupportedRule;
import io.staffos.datasource.jdbc.ExtractedSqlRules;
import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleGroup;
import io.staffos.datasource.jdbc.ExtractedSqlRules.FilterRuleCandidate;
import io.staffos.datasource.jdbc.ExtractedSqlRules.JoinRuleCandidate;
import io.staffos.datasource.jdbc.ExtractedSqlRules.MetricFormulaCandidate;
import io.staffos.datasource.jdbc.MetricRuleReader;
import io.staffos.datasource.jdbc.MetricRuleReader.TableJoin;
import io.staffos.datasource.jdbc.QueryRuleExtractor.ExtractionResult;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.ModelingService;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 一次采纳：先加关联，再加计算字段、指标和过滤条件，后面的规则可以使用前面加入的字段。任何一条不能采纳时全部不采纳。 */
final class RuleAdoption {
    /** 溯源记录中的对象类型，同时是漂移提示中的说法。 */
    static final Map<String, String> KINDS = kinds();

    private static final String FIELD = "DATASET_FIELD";
    private static final String JOIN = "DATASET_JOIN";
    private static final String METRIC = "DATASET_METRIC";
    private static final String FILTER = "DATASET_FILTER";

    /**
     * 用户选中的规则。
     *
     * @param joins 关联的指纹
     * @param filters 过滤条件的指纹
     * @param filterMetrics 过滤条件加入草稿中的哪些指标
     */
    record Selection(
            Set<String> cases,
            Set<String> joins,
            Set<String> metrics,
            Set<String> filters,
            Set<String> filterMetrics) {}

    /** 一条已采纳的规则，用于登记溯源。 */
    record Adopted(String kind, String name, String fingerprint) {}

    private final ModelingService modeling;
    private final RuleProvenanceStore provenance;
    private final Scope scope;
    private final String dataset;
    private final ExtractedSqlRules rules;
    private final ExtractionResult source;
    private final DataSourceType type;
    private final AdoptedMetrics metrics;
    private final Set<String> dimensions;

    private final List<Adopted> adopted = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();
    private DatasetSpec draft;

    RuleAdoption(
            ModelingService modeling,
            RuleProvenanceStore provenance,
            Scope scope,
            SemanticModel model,
            DatasetSpec draft,
            ExtractedSqlRules rules,
            ExtractionResult source,
            DataSourceType type) {
        this.modeling = modeling;
        this.provenance = provenance;
        this.scope = scope;
        this.dataset = draft.key();
        this.draft = draft;
        this.rules = rules;
        this.source = source;
        this.type = type;
        this.dimensions =
                model.dimensions().stream().map(Dimension::key).collect(Collectors.toSet());
        this.metrics =
                new AdoptedMetrics(
                        source,
                        type,
                        Set.copyOf(modeling.get(scope.tenant(), dataset).publishedMetrics()),
                        model,
                        key -> recorded(METRIC, key));
    }

    private static Map<String, String> kinds() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put(FIELD, "计算字段");
        out.put(JOIN, "关联");
        out.put(METRIC, "指标");
        out.put(FILTER, "过滤条件");
        return java.util.Collections.unmodifiableMap(out);
    }

    private boolean recorded(String kind, String name) {
        return provenance.find(scope.tenant(), kind, dataset + ":" + name).isPresent();
    }

    DatasetSpec draft() {
        return draft;
    }

    List<Adopted> adopted() {
        return List.copyOf(adopted);
    }

    List<String> names(String kind) {
        return adopted.stream().filter(a -> a.kind().equals(kind)).map(Adopted::name).toList();
    }

    List<String> fields() {
        return names(FIELD);
    }

    List<String> joins() {
        return names(JOIN);
    }

    List<String> metrics() {
        return names(METRIC);
    }

    List<String> filters() {
        return names(FILTER);
    }

    List<String> notes() {
        return metrics.notes();
    }

    void apply(Selection selected) {
        joins(new LinkedHashSet<>(selected.joins()));
        cases(new LinkedHashSet<>(selected.cases()));
        // 关联或计算字段没有加入时，指标会报出连带的错误，先让用户处理前面的问题。
        if (problems.isEmpty()) {
            metrics(new LinkedHashSet<>(selected.metrics()));
            filters(new LinkedHashSet<>(selected.filters()), selected.filterMetrics());
        }
        if (!problems.isEmpty()) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "以下规则不能采纳：" + String.join("；", problems));
        }
    }

    private void attempt(String name, Runnable step) {
        try {
            step.run();
        } catch (UnsupportedRule e) {
            problems.add("「" + name + "」" + e.getMessage());
        }
    }

    private void missing(Set<String> left) {
        left.forEach(name -> problems.add("「" + name + "」未通过三道关校验或不存在"));
    }

    private void cases(Set<String> wanted) {
        for (CaseRuleGroup g : rules.caseGroups()) {
            if (wanted.remove(g.targetAlias())) {
                attempt(
                        g.targetAlias(),
                        () -> {
                            boolean replaces = recorded(FIELD, g.targetAlias());
                            draft = AdoptedRules.add(draft, g, source, type, replaces, dimensions);
                            adopted.add(new Adopted(FIELD, g.targetAlias(), g.nodeFingerprint()));
                        });
            }
        }
        missing(wanted);
    }

    private void metrics(Set<String> wanted) {
        for (MetricFormulaCandidate m : rules.metricFormulas()) {
            if (wanted.remove(m.targetAlias())) {
                attempt(
                        m.targetAlias(),
                        () -> {
                            draft = metrics.metric(draft, m);
                            adopted.add(new Adopted(METRIC, m.targetAlias(), m.nodeFingerprint()));
                        });
            }
        }
        missing(wanted);
    }

    private void filters(Set<String> wanted, Set<String> targets) {
        if (!wanted.isEmpty() && targets.isEmpty()) {
            problems.add("请选择过滤条件要加入哪些指标");
            return;
        }
        for (FilterRuleCandidate f : rules.filters()) {
            if (wanted.remove(f.nodeFingerprint())) {
                for (String metric : targets) {
                    attempt(
                            f.columnName() + " → " + metric,
                            () -> {
                                DatasetSpec next =
                                        metrics.filter(draft, f.nodeFingerprint(), metric);
                                if (!next.equals(draft)) {
                                    draft = next;
                                    adopted.add(
                                            new Adopted(
                                                    FILTER,
                                                    metric + ":" + f.columnName(),
                                                    f.nodeFingerprint()));
                                }
                            });
                }
            }
        }
        missing(wanted);
    }

    private void joins(Set<String> wanted) {
        if (wanted.isEmpty()) {
            return;
        }
        attempt(
                "关联",
                () -> {
                    MetricRuleReader reader =
                            new MetricRuleReader(source, (table, column) -> column);
                    List<TableJoin> all = reader.joins(draft.base().table());
                    for (JoinRuleCandidate j : rules.joins()) {
                        if (wanted.remove(j.nodeFingerprint())) {
                            TableJoin found =
                                    all.stream()
                                            .filter(x ->
                                                    x.fingerprint().equals(j.nodeFingerprint()))
                                            .findFirst()
                                            .orElseThrow(
                                                    () -> new UnsupportedRule("源 SQL 中没有这条关联"));
                            attempt(found.lookup(), () -> join(found));
                        }
                    }
                    missing(wanted);
                });
    }

    private void join(TableJoin j) {
        var known =
                draft.joins().stream()
                        .filter(x -> x.table().equalsIgnoreCase(j.lookup()))
                        .findFirst();
        if (known.isPresent()) {
            if (AdoptedMetrics.same(known.get(), j)) {
                return;
            }
            throw new UnsupportedRule("草稿中已关联这张表，但关联方式或关联列与 SQL 不同，请先核对");
        }
        List<KeyPair> keys =
                j.keys().stream().map(k -> new KeyPair(k.baseColumn(), k.lookupColumn())).toList();
        var suggested =
                modeling.suggestJoin(
                        scope.tenant(),
                        dataset,
                        draft,
                        j.lookup(),
                        j.inner() ? JoinType.INNER : JoinType.LEFT,
                        keys);
        JoinCheck check = modeling.checkJoin(scope.tenant(), dataset, draft, suggested.join());
        if (!check.completed()) {
            throw new UnsupportedRule("关联检查没有完成，请稍后重试");
        }
        if (!check.lookupUnique()) {
            throw new UnsupportedRule("关联列在这张表中不唯一，关联后会重复计算主表的行");
        }
        List<JoinSpec> joins = new ArrayList<>(draft.joins());
        joins.add(suggested.join());
        List<FieldSpec> fields = new ArrayList<>(draft.fields());
        fields.addAll(suggested.fields());
        List<DimensionSpec> dims = new ArrayList<>(draft.dimensions());
        dims.addAll(suggested.dimensions());
        draft = draft.withModel(joins, fields, dims);
        adopted.add(new Adopted(JOIN, j.lookup(), j.fingerprint()));
    }
}

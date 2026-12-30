package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatabasePlanner.Candidate;
import io.staffos.modeling.DatabasePlanner.Catalog;
import io.staffos.modeling.DatabasePlanner.Proposal;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** 按一个事实或快照构造一份候选。只把本轮完整核实的维表关系写进可确认的方案。 */
final class PlanDraft {
    private final Catalog catalog;
    private final PlanTable item;
    private final DataSourceService sources;
    private final List<String> warnings = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final List<String> relations = new ArrayList<>();
    private final List<DatabasePlanner.ProposedTerm> terms = new ArrayList<>();
    private String status;
    private String grain = "";
    private String analysis = "";

    PlanDraft(Catalog catalog, PlanTable table, DataSourceService sources) {
        this.catalog = catalog;
        this.item = table;
        this.sources = sources;
        this.status = table.status();
    }

    Proposal prepare(Runnable checkpoint) {
        evidence.add("来源版本 " + catalog.source().version() + " · " + role());
        if (PlanRowPolicies.required(catalog.model(), item.spec())) {
            warnings.add(PlanRowPolicies.NOTICE);
        }
        if (catalog.truncated()) {
            warnings.add("同步目录已截断，仅分析圈选的独立底表，不能确认候选完整性，不加入关系。");
        }
        if (item.versioned()) {
            warnings.add("可能是历史版本或物理分区，本次仅分析单表，不拼接数据或连维表。");
        }
        if (item.protectedKey()) {
            warnings.add("无法核实完整身份字段，请管理员单独复核。");
        } else if (!item.primary().isEmpty()) {
            grain = String.join(" × ", item.primary());
            evidence.add("同步主键列 " + grain + "，同步列次序不代表实际键序。");
        } else {
            warnings.add("未提供主键，不能推定跨期唯一身份。");
        }
        if (item.spec().fields().stream().anyMatch(FieldSpec::suspectedSensitive)) {
            warnings.add("受保护列不参与建议，不展示列名或取值。");
        }
        if (!status.equals("READY")) {
            warnings.add(reason());
            return result(PlanTable.namespace(item.spec(), catalog.tables()));
        }
        var draft = catalog.probe() ? probe(checkpoint) : metadata();
        draft = PlanTable.namespace(draft, catalog.tables());
        draft = catalog.terms().enrich(draft, item, terms);
        if (!terms.isEmpty()) {
            evidence.add("生成了 " + terms.size() + " 个业务别名，请在发布前核对名称、单位和角色。");
        }
        if (!draft.dimensions().isEmpty() && catalog.tables().size() > 1) {
            evidence.add("发布检查会根据同源维度的键、角色及编码证据复核共享引用，不能仅凭同名合并。");
        }
        publishedComparison(draft);
        if (draft.metrics().isEmpty()) {
            status = "REVIEW";
            warnings.add("没有可确认的原子指标，请补充来源说明或通过单表入口手工核实。");
        }
        if (draft.metrics().stream().anyMatch(m -> m.unit().isBlank())) {
            warnings.add("部分度量未声明单位，请核实币种、倍率及可加性。");
        }
        if (SpecValidator.validate(
                        draft,
                        null,
                        catalog.model(),
                        catalog.source().type(),
                        catalog.tables().stream().map(PlanTable::table).toList())
                .stream()
                .anyMatch(Issue::blocking)) {
            status = "REVIEW";
            warnings.add("候选的数据类型、名称或依赖尚不能发布，请手工核实。");
        }
        return result(draft);
    }

    /** 对照同源、同域且当前用户可见的正式口径。这里只比较结构，不替代数字对账。 */
    private void publishedComparison(DatasetSpec draft) {
        var model = catalog.model();
        var existing =
                model.datasets().stream()
                        .filter(ds ->
                                ds.domain().equals(draft.domain())
                                        && ds.dataSource().equals(draft.dataSource())
                                        && ds.baseTables().contains(draft.base().table()))
                        .toList();
        if (existing.isEmpty()) {
            return;
        }
        warnings.add("同一主表已有可见模型。此次仅新增独立草稿，不能覆盖既有口径。");
        var names =
                existing.stream().map(ds -> ds.key()).collect(java.util.stream.Collectors.toSet());
        var approved =
                model.metrics().stream()
                        .filter(m ->
                                m.defaultCaliber() != null && m.domain().equals(draft.domain()))
                        .filter(m ->
                                io.staffos.semantic.service.SemanticSearch.queryable(
                                        model, m, catalog.scope()))
                        .filter(m ->
                                model.caliber(m.defaultCaliber())
                                        .filter(c ->
                                                c.dataset() != null
                                                        && names.contains(c.dataset())
                                                        && c.status()
                                                                == io.staffos.semantic.model.Enums
                                                                        .CaliberStatus.ACTIVE)
                                        .isPresent())
                        .map(m -> m.name() + (m.unit().isBlank() ? "" : "（" + m.unit() + "）"))
                        .sorted()
                        .toList();
        evidence.add("同主表已发布指标 " + approved.size() + " 个，本次建议 " + draft.metrics().size() + " 个。");
        if (!approved.isEmpty()) {
            evidence.add(
                    "既有口径（最多列 8 项） "
                            + String.join("、", approved.stream().limit(8).toList())
                            + "。未继承历史过滤或汇率，发布前请按相同日期核对。");
        }
    }

    private String role() {
        return switch (item.role()) {
            case "FACT" -> "按原表明细或汇总粒度独立建模";
            case "SNAPSHOT" -> "周期快照，只建议已验证的期末指标";
            case "DIMENSION" -> "对象资料，作为可复核的维表";
            case "HISTORY" -> "历史版本，需按业务时点校验区间";
            case "BRIDGE" -> "桥表，可能产生多对多扩行";
            default -> "无法证明事实、快照或资料表角色";
        };
    }

    private String reason() {
        if (item.ambiguous()) {
            return "当前底表名称跨模式重名，无法安全绑定。";
        }
        if (!item.safe()) {
            return "仅支持可直接建模的已同步物理表。";
        }
        return switch (item.role()) {
            case "DIMENSION" -> "仅供关系核对，不独立生成可加指标。";
            case "BRIDGE", "HISTORY" -> "不自动连接，不合并到其他事实表。";
            case "UNKNOWN" -> "缺少可靠的业务角色或度量依据。请核对字段说明及一行代表的对象。";
            default -> "请核实唯一主时间、对象键与可见度量。";
        };
    }

    private List<TableMeta> lookups() {
        return item.versioned() ? List.of() : catalog.lookups();
    }

    private DatasetSpec metadata() {
        evidence.add("仅用同步目录，未访问业务库，未经实际键序、唯一性或对账核验。");
        var spec = item.spec();
        if (catalog.source().type() == DataSourceType.FILE) {
            warnings.add("文件批次需要单独核验行标识与计量，目录模式不读取文件行。");
            return spec;
        }
        for (var target : lookups()) {
            if (!target.schema().equals(item.table().schema())) {
                continue;
            }
            var keys =
                    target.columns().stream()
                            .filter(TableMeta.Column::primaryKey)
                            .map(TableMeta.Column::name)
                            .toList();
            if (keys.stream()
                    .allMatch(k ->
                            spec.fields().stream()
                                    .anyMatch(f ->
                                            !f.suspectedSensitive()
                                                    && f.column().equalsIgnoreCase(k)))) {
                relations.add(
                        "待核实，不采用 · "
                                + target.qualifiedName()
                                + " · 同名键 "
                                + String.join(" + ", keys));
            }
        }
        var model = SemanticModel.builder().build();
        var fields = ModelConcepts.describe(spec, item.table(), model, item.primary());
        var kind = ModelConcepts.kind(item.table(), fields);
        // 未读取外键约束时不能把命中的某个身份列直接作为去重人数。
        var ideas =
                new MetricIdeas(
                        spec,
                        item.table(),
                        item.primary(),
                        model,
                        kind,
                        null,
                        java.util.Set.of(),
                        sources);
        var notes = new ArrayList<String>();
        var offered =
                fields.stream()
                        .flatMap(f -> ideas.of(f, notes).stream())
                        .filter(m -> {
                            var aggregation = m.aggregation();
                            return aggregation != null
                                    && aggregation.function() != AggFunction.COUNT_DISTINCT;
                        })
                        .filter(this::compatible)
                        .toList();
        var metrics = ModelEvidence.unambiguous(offered, notes);
        metrics = MetricAliases.stable(metrics, spec, model, catalog.scope(), notes);
        metrics =
                PriceBasis.paired(
                        metrics, new QuantityProof(catalog.source(), item.table(), spec), notes);
        if (!notes.isEmpty()) {
            warnings.add("有待核实或不支持的口径，需在单表编辑器中逐项确认。");
        }
        return new DatasetSpec(
                spec.key(),
                spec.name(),
                spec.description(),
                spec.domain(),
                spec.dataSource(),
                grain,
                spec.freshnessSla(),
                spec.base(),
                List.of(),
                spec.timeField(),
                spec.fields(),
                spec.dimensions(),
                metrics,
                spec.segments(),
                List.of());
    }

    private boolean compatible(MetricSpec metric) {
        return !item.role().equals("SNAPSHOT") || metric.additivity() == Additivity.SEMI_ADDITIVE;
    }

    private DatasetSpec probe(Runnable checkpoint) {
        evidence.add("已申请有限探测，键匹配只覆盖样本，未完成业务对账。");
        try {
            var automatic =
                    new AutoModeler(
                            catalog.scope(),
                            item.spec(),
                            sources,
                            catalog.source(),
                            item.table(),
                            lookups(),
                            checkpoint);
            var proposed = automatic.propose(catalog.scope(), this::choices);
            checkpoint.run();
            return proposed;
        } catch (BiException ex) {
            if (ex.code() != ErrorCode.CONFLICT) {
                throw ex;
            }
            status = "REVIEW";
            warnings.add("无法核实实时键或批次，请重新同步。");
            return item.spec();
        }
    }

    private List<String> choices(AutoModeler.Advice plan, boolean complete) {
        analysis = plan.signature();
        grain = plan.grain();
        evidence.add(plan.grainBasis());
        var ids = new ArrayList<String>();
        if (!grain.isBlank()) {
            ids.add("grain");
        }
        plan.fields().stream()
                .filter(AutoModeler.BusinessField::rename)
                .forEach(f -> ids.add("field:" + f.key()));
        plan.metrics().stream().filter(this::compatible).forEach(m -> ids.add("metric:" + m.key()));
        boolean incomplete = !complete;
        if (incomplete) {
            warnings.add("关联核对未完成，保留独立底表，不自动加入关系。");
        }
        for (var r : plan.relations()) {
            addRelation(r, plan.relations(), ids, incomplete);
        }
        if (!plan.warnings().isEmpty()) {
            warnings.add("单表检查有保留项，请在数据集编辑器中复核身份与口径。");
        }
        return ids;
    }

    private void addRelation(
            AutoModeler.Relation r,
            List<AutoModeler.Relation> all,
            List<String> ids,
            boolean incomplete) {
        var target =
                lookups().stream()
                        .filter(t -> t.name().equals(r.table()))
                        .findFirst()
                        .orElseThrow();
        if (r.keys().stream().anyMatch(k -> !safePair(k, target))) {
            warnings.add("存在未核实的关联键，该路径已排除。");
            return;
        }
        var columns = r.keys().stream().map(DatasetSpec.KeyPair::baseColumn).sorted().toList();
        boolean unique =
                all.stream()
                                .filter(t ->
                                        t.keys().stream()
                                                .map(DatasetSpec.KeyPair::baseColumn)
                                                .sorted()
                                                .toList()
                                                .equals(columns))
                                .count()
                        == 1;
        boolean use =
                !incomplete
                        && unique
                        && r.status().equals("READY")
                        && r.evidence().startsWith(RelationFinder.DECLARED);
        if (use) {
            ids.add("join:" + r.id());
        }
        var keys = r.keys().stream().map(k -> k.baseColumn() + " → " + k.lookupColumn()).toList();
        relations.add(
                (use ? "采用左关联" : "待核实，不采用")
                        + " · "
                        + r.role()
                        + " · "
                        + target.qualifiedName()
                        + " · "
                        + String.join(" + ", keys)
                        + " · "
                        + r.basis()
                        + " · "
                        + r.reason()
                        + " · 样本匹配 "
                        + r.matched()
                        + "/"
                        + r.sampled()
                        + " · 空键 "
                        + r.nullRows()
                        + " · "
                        + (!r.completed() ? "核验未完成" : r.unique() ? "目标非空键唯一" : "目标键重复"));
    }

    private boolean safePair(DatasetSpec.KeyPair pair, TableMeta target) {
        return item.spec().fields().stream()
                        .anyMatch(f ->
                                !f.suspectedSensitive()
                                        && f.column().equalsIgnoreCase(pair.baseColumn()))
                && target.columns().stream()
                        .anyMatch(c ->
                                c.name().equalsIgnoreCase(pair.lookupColumn())
                                        && !ModelConcepts.sensitive(c));
    }

    private Proposal result(DatasetSpec d) {
        var metrics = d.metrics().stream().map(PlanDraft::display).toList();
        var dimensions = d.dimensions().stream().map(DatasetSpec.DimensionSpec::name).toList();
        var goalWords =
                d.metrics().stream()
                        .flatMap(m -> Stream.concat(Stream.of(m.name()), m.synonyms().stream()))
                        .map(MetricAliases::normalized)
                        .filter(v -> v.length() >= 2)
                        .toList();
        var goals =
                catalog.goals().stream()
                        .filter(task ->
                                goalWords.stream()
                                        .anyMatch(t -> MetricAliases.normalized(task).contains(t)))
                        .toList();
        if (!goals.isEmpty()) {
            evidence.add("任务按可见指标名称或别名匹配，仅表示相关性，未核实完整业务条件。");
        }
        if (!metrics.isEmpty()) {
            evidence.add(
                    "可答示例："
                            + (dimensions.isEmpty() ? "" : "按" + dimensions.getFirst() + "分组，")
                            + "查询"
                            + d.metrics().getFirst().name()
                            + "。仅说明可用口径，未取数、未对账。");
            evidence.add(
                    item.role().equals("SNAPSHOT")
                            ? "反例：月内每日余额相加会重复计算存量。"
                            : "反例：仅按复合键的一列关联，或把两份明细直接拼接，可能重复累计。");
        } else {
            evidence.add("未生成可直接核算的指标，未对账。");
        }
        String signature =
                Hashing.sha256(List.of(catalog.stamp(), d, analysis, status, relations).toString());
        var candidate =
                new Candidate(
                        item.table().qualifiedName(),
                        d.key(),
                        d.name(),
                        item.role(),
                        status,
                        grain,
                        Objects.toString(d.timeField(), ""),
                        metrics,
                        dimensions,
                        relations,
                        terms,
                        evidence,
                        warnings,
                        goals,
                        signature);
        return new Proposal(candidate, d);
    }

    private static String display(MetricSpec metric) {
        var op = metric.aggregation();
        String formula = op == null ? "派生" : op.function() + "(" + op.field() + ")";
        String unit = metric.unit().isBlank() ? "单位待确认" : metric.unit();
        return metric.name()
                + " · "
                + formula
                + " · "
                + unit
                + (metric.additivity() == Additivity.SEMI_ADDITIVE ? " · 期末值" : "");
    }
}

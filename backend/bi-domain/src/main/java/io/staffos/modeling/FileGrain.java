package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** 文件表只在本地快照上核对候选行标识。检查批次的唯一性不等于对象的业务唯一性。 */
final class FileGrain {
    private static final Pattern KEY =
            Pattern.compile("(?i).*(?:编号|单号|流水号|标识|(?:^|[_-])id|[\\p{IsHan}]id)$");

    private static final Pattern EVENT_NUMBER = Pattern.compile("[批轮场班]号");
    private static final Pattern TECHNICAL_ID = Pattern.compile("(?i)[a-z][a-z0-9_-]*[_-]id");

    private FileGrain() {}

    static boolean identifier(String name) {
        return KEY.matcher(name.strip()).matches() || EVENT_NUMBER.matcher(name.strip()).matches();
    }

    /** 业务记录的标识和恰好没有重复的分类编码含义不同。字段角色只作为建议，保留原有筛选绑定。 */
    static List<AutoModeler.BusinessField> suggestRole(
            DatasetSpec draft, List<AutoModeler.BusinessField> fields, List<String> checked) {
        if (checked.size() != 1 || !draft.grain().isBlank()) {
            return fields;
        }
        return fields.stream()
                .map(f -> {
                    FieldSpec original = draft.field(f.key()).orElseThrow();
                    if (!checked.getFirst().equalsIgnoreCase(original.column())
                            || f.protectedField()
                            || f.role() != SemanticType.DIMENSION
                            || !recordIdentity(draft, f.name())
                                    && !TECHNICAL_ID.matcher(f.name()).matches()) {
                        return f;
                    }
                    return new AutoModeler.BusinessField(
                            f.key(),
                            f.name(),
                            SemanticType.IDENTIFIER,
                            f.dimension(),
                            TECHNICAL_ID.matcher(f.name()).matches()
                                    ? "当前批次标识非空且唯一，不能据此推断业务对象、外键关系或计数单位。原维度仍可用于筛选。"
                                    : "当前批次编号非空且唯一，建议作为记录标识。原维度仍可用于筛选，采用指标不更改字段角色。",
                            false,
                            f.rename(),
                            f.dataType(),
                            f.nullable(),
                            f.primaryPosition());
                })
                .toList();
    }

    static boolean recordIdentity(DatasetSpec draft, String name) {
        String noun = FieldNames.entity(name);
        if (EVENT_NUMBER.matcher(name).matches()
                || name.matches("(?i)编号|ID|单号|.*流水号|.*(?:单|记录|凭证)(?:编号|号|标识|ID)")
                || !countUnit(noun).isEmpty()) {
            return true;
        }
        // 只有标识对象与主表声明一致，或与该表的主事件时间相对应时，才有理由把它当作本表记录。
        if (noun.length() < 2 || noun.equals(name)) {
            return false;
        }
        if (noun.equals(FieldNames.noun(draft.name()))) {
            return true;
        }
        return draft.fields().stream()
                .filter(f -> f.key().equals(draft.timeField()))
                .filter(f ->
                        f.role() == SemanticType.TIME
                                && !f.hidden()
                                && !f.suspectedSensitive()
                                && f.sensitivity() == 0)
                .anyMatch(f -> f.name().equals(noun + "时间") || f.name().equals(noun + "日期"));
    }

    /** 记录名称以计量词和「次」结尾时可以区分记录次数与对象数；其余保留通用的记录单位。 */
    static String countUnit(String noun) {
        if (!noun.matches(".*[批轮场班]次")) {
            return "";
        }
        return noun.substring(noun.length() - 2, noun.length() - 1);
    }

    static List<String> check(
            int clearance,
            DatasetSpec draft,
            DataSourceService sources,
            DataSourceRecord source,
            TableMeta table,
            TableKind kind,
            List<String> warnings) {
        if (!kind.canCountRows()
                || FieldNames.master(draft.name())
                || FieldNames.summary(draft.name())) {
            warnings.add("待核实：请确认主表是否为明细，暂不建议记录数或逐行平均。");
            return List.of();
        }
        var candidates =
                table.columns().stream()
                        .filter(c -> !ModelConcepts.sensitive(c))
                        .filter(c -> identifier(Objects.toString(c.remarks(), "")))
                        .toList();
        candidates = explicitKey(draft, candidates);
        if (candidates.size() != 1) {
            warnings.add(
                    candidates.isEmpty() ? "待核实：没有明确的行标识，请确认一行代表什么。" : "待核实：有多个候选标识，请先核对记录和对象的区别。");
            return List.of();
        }
        var column = candidates.getFirst();
        if (!available(draft, clearance, column)
                || !unique(sources, source, table, column.name())) {
            warnings.add("已阻止按编号计数：当前批次未证明编号非空且唯一，请核对重复、缺失或检查权限。");
            return List.of();
        }
        return List.of(column.name());
    }

    private static List<TableMeta.Column> explicitKey(
            DatasetSpec draft, List<TableMeta.Column> candidates) {
        if (candidates.size() > 1) {
            // 编辑者显式指定的标识也需要整批验证。若有多个显式标识，不猜测复合键或主次。
            var chosen =
                    draft.fields().stream()
                            .filter(f ->
                                    f.role() == SemanticType.IDENTIFIER
                                            && f.alias().equals(draft.base().alias()))
                            .filter(f ->
                                    !f.calculated()
                                            && !f.hidden()
                                            && !f.suspectedSensitive()
                                            && f.sensitivity() == 0)
                            .toList();
            if (chosen.size() == 1 && recordIdentity(draft, chosen.getFirst().name())) {
                candidates =
                        candidates.stream()
                                .filter(c -> c.name().equalsIgnoreCase(chosen.getFirst().column()))
                                .toList();
            }
        }
        return candidates;
    }

    private static boolean available(DatasetSpec draft, int clearance, TableMeta.Column column) {
        var allowed =
                draft.fields().stream()
                        .filter(f ->
                                f.alias().equals(draft.base().alias())
                                        && f.column().equalsIgnoreCase(column.name())
                                        && !f.calculated()
                                        && !f.hidden()
                                        && !f.suspectedSensitive()
                                        && f.sensitivity() == 0
                                        && f.sensitivity() <= clearance
                                        && f.name().equals(column.remarks())
                                        && f.dataType().equalsIgnoreCase(column.dataType())
                                        && (f.role() == SemanticType.DIMENSION
                                                || f.role() == SemanticType.IDENTIFIER
                                                        && (recordIdentity(draft, f.name())
                                                                || SourceDictionary.present(f))))
                        .toList();
        return allowed.size() == 1;
    }

    private static boolean unique(
            DataSourceService sources, DataSourceRecord source, TableMeta table, String column) {
        // 表和列均来自文件加载器的固定命名，禁止使用客户端标识或用户表头拼接查询。
        if (source.type() != DataSourceType.FILE
                || !"uploaded_data".equalsIgnoreCase(table.name())
                || !column.matches("(?i)field_[1-9][0-9]*")) {
            return false;
        }
        try {
            // 只读引擎对连接、超时和回收统一处理，行数限制仅作用于最终的一行汇总。
            var totals =
                    sources.select(
                                    source.tenant(),
                                    source.key(),
                                    "SELECT COUNT(*), COUNT(DISTINCT "
                                            + column
                                            + ") FROM uploaded_data",
                                    List.of(),
                                    Map.of(),
                                    1)
                            .rows()
                            .getFirst();
            return totals.getFirst() instanceof Number rows
                    && totals.getLast() instanceof Number distinct
                    && rows.longValue() > 0
                    && rows.longValue() == distinct.longValue();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** 采用后只绑定批次与物理字段。用户可以在草稿中修订显示名称和单位。 */
    static String evidence(DataSourceRecord source, FieldSpec f, AggFunction function) {
        var original =
                Hashing.sha256(
                        List.of(
                                        source.tenant(),
                                        source.key(),
                                        source.createdAt(),
                                        source.version(),
                                        f.key(),
                                        f.alias(),
                                        f.column(),
                                        f.dataType(),
                                        f.role(),
                                        function)
                                .toString());
        if (!SourceDictionary.present(f)) {
            return original;
        }
        return "v2:" + Hashing.sha256(original + "\n" + f.name() + "\n" + f.description());
    }

    static void validate(
            DataSourceRecord source,
            DatasetSpec draft,
            @org.jspecify.annotations.Nullable DatasetSpec published,
            List<Issue> issues) {
        for (var metric : draft.metrics()) {
            var evidence = metric.fileEvidence();
            if (evidence != null
                    && (evidence.startsWith("v2:")
                            || published == null
                            || published.metric(metric.key()).filter(metric::equals).isEmpty())
                    && !FileGrain.current(source, draft, metric)) {
                issues.add(Issue.error("metric:" + metric.key(), "文件批次、字段或来源字典已变化，请重新分析并核实口径。"));
            }
        }
    }

    static boolean current(DataSourceRecord source, DatasetSpec draft, MetricSpec metric) {
        var agg = metric.aggregation();
        if (source.type() != DataSourceType.FILE || agg == null) {
            return false;
        }
        var field = draft.field(agg.field()).orElse(null);
        if (field != null && SourceDictionary.present(field)) {
            try {
                var dictionary = SourceDictionary.read(source, field);
                String unit =
                        agg.function() == AggFunction.COUNT
                                ? dictionary.counter()
                                : dictionary.unit();
                if (!dictionary.basis().isEmpty()) {
                    if (agg.function() != AggFunction.AVG) {
                        return false;
                    }
                    unit =
                            PriceBasis.parse(
                                            dictionary.name(),
                                            dictionary.unit() + "/" + dictionary.basis())
                                    .unit();
                }
                if (unit.isBlank() || !unit.equals(metric.unit())) {
                    return false;
                }
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        return draft.field(agg.field())
                .filter(f -> !f.calculated() && f.alias().equals(draft.base().alias()))
                .map(f -> evidence(source, f, agg.function()).equals(metric.fileEvidence()))
                .orElse(false);
    }
}

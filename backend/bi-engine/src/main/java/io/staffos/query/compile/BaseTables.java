package io.staffos.query.compile;

import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.compile.SemanticCompiler.Branch;
import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TableFamily;
import io.staffos.semantic.model.TimePartitionBinding;
import io.staffos.semantic.service.CaliberText;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 一次编译读取哪些表：选择分段底表、拼接关联表，并生成底表和口径切换的提示。 */
final class BaseTables {
    private BaseTables() {}

    /** 本期或对比期跨过口径切换日时加入提示，不影响取数。 */
    static void caliberNotices(
            SemanticModel model,
            List<BoundMetric> metrics,
            @Nullable ResolvedTime time,
            List<String> warnings) {
        if (time == null) {
            return;
        }
        List<Period> periods = new ArrayList<>(List.of(time.period()));
        periods.addAll(time.compare().values());
        for (BoundMetric m : metrics) {
            var timeline =
                    CaliberTimeline.analyze(model, m.metric().key(), m.caliber().id(), periods);
            if (timeline.crossedSwitchBoundary() && !warnings.contains(timeline.notice())) {
                warnings.add(timeline.notice());
            }
        }
    }

    /**
     * 检查分段底表能否覆盖每个区间，并返回本次实际读取的底表，写入血缘。没有配置分段的数据集不受影响。
     *
     * @return 数据集标识到底表说明
     */
    static Map<String, String> read(List<Branch> branches, List<String> warnings, boolean latest) {
        Map<String, Set<TimePartitionBinding>> used = new LinkedHashMap<>();
        Map<String, String> out = new LinkedHashMap<>();
        for (Branch br : branches) {
            Dataset ds = br.dataset();
            TableFamily family = ds.family();
            if (family == null) {
                continue;
            }
            DatasetField time = SemanticCompiler.timeField(ds, br.timeField());
            List<TimePartitionBinding> read = family.segments();
            if (CaliberTimeline.switchesOn(ds, time)) {
                CaliberTimeline.requireCovered(
                        ds, br.period(), br.suffix().isEmpty() ? "查询区间" : "对比期");
                if (!latest) {
                    read = family.overlapping(br.period().start(), br.period().end());
                }
            } else {
                String note =
                        "数据集「"
                                + ds.name()
                                + "」的底表按 "
                                + CaliberText.field(ds.timeField(), ds)
                                + " 分段，本次按 "
                                + CaliberText.field(time.key(), ds)
                                + " 筛选，只统计 "
                                + CaliberText.field(ds.timeField(), ds)
                                + " 在分段日期内且不为空的记录";
                if (!warnings.contains(note)) {
                    warnings.add(note);
                }
            }
            used.computeIfAbsent(ds.key(), k -> new LinkedHashSet<>()).addAll(read);
        }
        for (Branch br : branches) {
            Dataset ds = br.dataset();
            TableFamily family = ds.family();
            Set<TimePartitionBinding> read = used.get(ds.key());
            if (family == null || read == null || out.containsKey(ds.key())) {
                continue;
            }
            List<TimePartitionBinding> ordered =
                    family.segments().stream().filter(read::contains).toList();
            out.put(ds.key(), TableFamily.describe(ordered));
            if (ordered.size() > 1) {
                String days =
                        ordered.stream()
                                .skip(1)
                                .map(b -> String.valueOf(b.effectiveFrom()))
                                .collect(Collectors.joining("、"));
                warnings.add(
                        "数据集「"
                                + ds.name()
                                + "」的底表在 "
                                + days
                                + " 切换，本次按日期读取了 "
                                + ordered.size()
                                + " 段底表");
            }
        }
        return out;
    }

    /**
     * @param period 选择分段底表的日期范围；为空时读取全部分段
     * @param usedIn 使用底表列的其余 SQL，分段合并时只取其中出现的列
     */
    static Sql from(
            Dataset ds,
            Set<String> aliases,
            @Nullable Period period,
            String usedIn,
            Dialect dialect) {
        Sql joins = new Sql().add(" " + ds.baseAlias());
        for (Dataset.Join j : orderedJoins(ds, aliases)) {
            joins.add(j.type() == JoinType.LEFT ? " LEFT JOIN " : " JOIN ")
                    .add(joinSource(ds, j, dialect))
                    .add(" ")
                    .add(j.alias())
                    .add(" ON ")
                    .add(condition(ds, j, dialect));
        }
        Set<String> columns = CaliberTimeline.columnsRead(ds, usedIn + joins.text());
        for (FieldFilter ff : ds.baseFilters()) {
            ds.field(ff.field())
                    .filter(f -> !f.calculated() && ds.baseAlias().equals(f.alias()))
                    .map(BaseTables::bareColumn)
                    .ifPresent(c -> columns.add(c.toLowerCase(java.util.Locale.ROOT)));
        }
        return CaliberTimeline.resolveTableFamilySource(ds, period, columns, dialect).add(joins);
    }

    /**
     * 解析本次查询需要的关联表，自动补齐 2 级雪花维表的上级关联表，并按深度排序（1 级维表在前、2 级雪花维表在后）。
     */
    static List<Dataset.Join> orderedJoins(Dataset ds, Set<String> aliases) {
        Set<String> needed = new LinkedHashSet<>(aliases);
        for (Dataset.Join j : ds.joins()) {
            String parent = j.parentAlias();
            if (needed.contains(j.alias()) && parent != null) {
                needed.add(parent);
            }
        }
        List<Dataset.Join> depth1 = new ArrayList<>();
        List<Dataset.Join> depth2 = new ArrayList<>();
        for (Dataset.Join j : ds.joins()) {
            if (!needed.contains(j.alias())) {
                continue;
            }
            String parent = j.parentAlias();
            if (parent == null || parent.equals(ds.baseAlias())) {
                depth1.add(j);
            } else {
                depth2.add(j);
            }
        }
        depth1.addAll(depth2);
        return depth1;
    }

    /** 来源表级过滤：若关联表声明了默认过滤，下推到 JOIN 之前的单表子查询 WHERE 中。 */
    static Sql joinSource(Dataset ds, Dataset.Join join, Dialect dialect) {
        if (join.filters().isEmpty()) {
            return new Sql().add(join.table());
        }
        Sql where = tableFilters(ds, join.alias(), join.filters(), dialect);
        if (where.text().isEmpty()) {
            return new Sql().add(join.table());
        }
        return new Sql()
                .add("(SELECT * FROM ")
                .add(join.table())
                .add(" WHERE ")
                .add(where)
                .add(")");
    }

    /** 将作用于单一物理表别名的 FieldFilter 编译为参数化单表 WHERE 谓词（不含表别名前缀）。 */
    static Sql tableFilters(Dataset ds, String alias, List<FieldFilter> filters, Dialect dialect) {
        Sql sql = new Sql();
        boolean first = true;
        for (FieldFilter ff : filters) {
            DatasetField df = ds.field(ff.field()).orElse(null);
            if (df == null || df.calculated() || !alias.equals(df.alias())) {
                continue;
            }
            String col = dialect.identifier(bareColumn(df));
            sql.add(first ? "" : " AND ")
                    .add(
                            Predicates.predicate(
                                    col, ff.op(), Predicates.typed(ff.values(), df), dialect));
            first = false;
        }
        return sql;
    }

    private static String bareColumn(DatasetField f) {
        int dot = f.expr().indexOf('.');
        return dot < 0 ? f.expr() : f.expr().substring(dot + 1);
    }

    static Sql condition(Dataset ds, Dataset.Join join, Dialect dialect) {
        Sql sql = new Sql().add(join.on());
        var binding = join.binding();
        var window = binding == null ? null : binding.window();
        if (window == null) {
            return sql;
        }
        String from = join.alias() + "." + window.startColumn();
        String to = join.alias() + "." + window.endColumn();
        Sql time = new Sql();
        if (window.factColumn() != null) {
            time.add(ds.baseAlias() + "." + window.factColumn());
        } else {
            var value = java.util.Objects.requireNonNull(window.observation());
            time.param(window.day() ? value.toLocalDate() : value, dialect);
        }
        // 左闭右开。观察时间在上下界各用一个绑定，顺序与最终 SQL 完全一致。
        return sql.add(" AND ")
                .add(from)
                .add(" <= ")
                .add(time)
                .add(" AND (")
                .add(to)
                .add(" IS NULL OR ")
                .add(time)
                .add(" < ")
                .add(to)
                .add(")");
    }
}

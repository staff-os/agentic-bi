package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.DataSourceType.Protocol;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TableFamily;
import io.staffos.semantic.model.TimePartitionBinding;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** 检查按日期切换的底表：日期不重叠、不留空，每张表都已同步，数据集用到的列在每张表中都有且类型兼容。任何一项不满足都会使合并结果偏大、偏小或报错，因此全部阻止发布。 */
final class SegmentChecks {
    /** 问题所在位置，编辑器据此定位。 */
    static final String TARGET = "segments";

    static final int MAX_SEGMENTS = 20;
    private static final int MAX_LABEL = 64;
    private static final Pattern NUMBER =
            Pattern.compile(".*(INT|DEC|NUM|DOUBLE|FLOAT|REAL|MONEY|SERIAL).*");

    private SegmentChecks() {}

    static void check(
            DatasetSpec spec,
            SemanticModel model,
            DataSourceType type,
            List<TableMeta> tables,
            List<Issue> out) {
        List<TimePartitionBinding> segments = spec.segments();
        if (segments.isEmpty()) {
            return;
        }
        if (spec.base().customSql()) {
            error(out, "自定义 SQL 数据集不能按日期切换底表，请在 SQL 中合并");
            return;
        }
        if (segments.size() > MAX_SEGMENTS) {
            error(out, "最多配置 " + MAX_SEGMENTS + " 段底表");
            return;
        }
        if (segments.stream().anyMatch(s -> s.targetTable() == null || s.targetTable().isBlank())) {
            error(out, "请为每一段选择底表");
            return;
        }
        if (segments.stream()
                .map(TimePartitionBinding::label)
                .filter(Objects::nonNull)
                .anyMatch(label -> label.length() > MAX_LABEL)) {
            error(out, "分段说明最多 " + MAX_LABEL + " 个字符");
        }
        TableFamily.problems(segments).forEach(p -> error(out, p));
        if (segments.stream()
                .noneMatch(s -> s.targetTable().equalsIgnoreCase(spec.base().table()))) {
            error(out, "主表 " + spec.base().table() + " 须是其中一段");
        }
        List<TableMeta> metas = new ArrayList<>();
        for (String table : new TableFamily(segments, List.of()).tables()) {
            Optional<TableMeta> meta =
                    tables.stream().filter(t -> t.name().equalsIgnoreCase(table)).findFirst();
            if (!SpecValidator.safeTable(table, type)) {
                error(out, "表名 " + table + " 含有平台暂不支持的字符或大小写");
            } else if (meta.isEmpty()) {
                error(out, "表 " + table + " 不在最近一次同步的元数据中，请先在数据源中同步");
            } else {
                metas.add(meta.get());
            }
        }
        columns(spec, model, type, metas, out);
        switchColumn(spec, type, metas, out);
    }

    /** 读取草稿数据前调用；有错误时拒绝。 */
    static void require(
            DatasetSpec spec, SemanticModel model, DataSourceType type, List<TableMeta> tables) {
        List<Issue> issues = new ArrayList<>();
        check(spec, model, type, tables, issues);
        if (issues.stream().anyMatch(Issue::blocking)) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "按日期切换的底表有错误，修正后才能读取数据", Map.of("issues", issues));
        }
    }

    private static void columns(
            DatasetSpec spec,
            SemanticModel model,
            DataSourceType type,
            List<TableMeta> metas,
            List<Issue> out) {
        TableMeta base =
                metas.stream()
                        .filter(t -> t.name().equalsIgnoreCase(spec.base().table()))
                        .findFirst()
                        .orElse(null);
        for (String name : SpecCompiler.baseColumns(spec)) {
            TableMeta.Column expected = base == null ? null : column(base, name);
            for (TableMeta t : metas) {
                TableMeta.Column found = column(t, name);
                if (found == null) {
                    error(out, "表 " + t.name() + " 缺少列 " + name + "，数据集正在使用它");
                    continue;
                }
                if (!type.foundUnquoted(found.name())) {
                    error(out, "表 " + t.name() + " 的列 " + found.name() + " 大小写平台暂不支持");
                } else if (expected != null
                        && !compatible(expected.dataType(), found.dataType(), type.protocol())) {
                    error(
                            out,
                            "列 "
                                    + name
                                    + " 的类型不兼容："
                                    + base.name()
                                    + " 是 "
                                    + expected.dataType()
                                    + "，"
                                    + t.name()
                                    + " 是 "
                                    + found.dataType());
                }
                sensitivity(spec, model, t, name, out);
            }
        }
    }

    /** 同一列在其他数据集中登记为更高密级时，不能借分段降低保护。 */
    private static void sensitivity(
            DatasetSpec spec, SemanticModel model, TableMeta t, String name, List<Issue> out) {
        int declared =
                spec.fields().stream()
                        .filter(f -> !f.calculated() && f.alias().equals(spec.base().alias()))
                        .filter(f -> f.column().equalsIgnoreCase(name))
                        .mapToInt(FieldSpec::sensitivity)
                        .max()
                        .orElse(0);
        boolean lowered =
                !t.name().equalsIgnoreCase(spec.base().table())
                        && model.table(spec.dataSource(), t.name()).stream()
                                .flatMap(p -> p.columns().stream())
                                .anyMatch(c ->
                                        c.name().equalsIgnoreCase(name)
                                                && c.sensitivity() > declared);
        if (lowered) {
            error(out, "表 " + t.name() + " 的列 " + name + " 已登记更高的敏感级别，请先提高本数据集中该字段的级别");
        }
    }

    private static void switchColumn(
            DatasetSpec spec, DataSourceType type, List<TableMeta> metas, List<Issue> out) {
        FieldSpec time = spec.field(String.valueOf(spec.timeField())).orElse(null);
        if (time == null) {
            return;
        }
        if (time.calculated() || !time.alias().equals(spec.base().alias())) {
            error(out, "主时间字段须是主表上的日期列，才能按日期切换底表");
            return;
        }
        for (TableMeta t : metas) {
            TableMeta.Column c = column(t, time.column());
            if (c != null && !kind(c.dataType(), type.protocol()).startsWith("DATE")) {
                error(
                        out,
                        "表 "
                                + t.name()
                                + " 的列 "
                                + time.column()
                                + " 是 "
                                + c.dataType()
                                + "，切换底表需要日期或时间戳类型");
            }
        }
    }

    /** 关联检查默认只看主表，其余各段也要核对，否则跨段时维度会缺失或指标被放大。 */
    static void joins(
            DataSourceService sources,
            String tenant,
            DataSourceRecord source,
            DatasetSpec draft,
            JoinSpec join,
            List<Issue> out) {
        boolean broken = out.stream().anyMatch(i -> i.blocking() && i.target().equals(TARGET));
        String parentAlias = join.parentAlias();
        boolean snowflakeChild =
                parentAlias != null
                        && !parentAlias.isBlank()
                        && !draft.base().alias().equals(parentAlias);
        if (draft.segments().isEmpty() || broken || snowflakeChild) {
            return;
        }
        for (String table : draft.baseTables()) {
            if (table.equalsIgnoreCase(draft.base().table())) {
                continue;
            }
            List<Issue> found = new ArrayList<>();
            var left = join.keys().stream().map(KeyPair::baseColumn).toList();
            var right = join.keys().stream().map(KeyPair::lookupColumn).toList();
            var check =
                    join.evidence() != null
                            ? sources.inspectJoin(
                                    tenant, source.key(), table, join.table(), left, right, true)
                            : sources.checkJoin(
                                    tenant, source.key(), table, join.table(), left, right);
            PublishChecks.joinIssues(join, check, found);
            found.forEach(i ->
                    out.add(new Issue(i.level(), i.target(), "底表 " + table + "：" + i.message())));
        }
    }

    static boolean compatible(String a, String b, Protocol protocol) {
        // ClickHouse 合并时不做跨类型转换，Oracle 不能混用字符集。
        return protocol == Protocol.CLICKHOUSE
                ? plain(a).equals(plain(b))
                : kind(a, protocol).equals(kind(b, protocol));
    }

    private static String plain(String type) {
        return type.toUpperCase(Locale.ROOT)
                .replaceAll("(NULLABLE|LOWCARDINALITY)\\(", "")
                .replaceAll("\\([^)]*\\)|\\)", "")
                .strip();
    }

    /** 能直接合并的类型归为一类；日期与时间戳的比较方式不同，分开处理。 */
    private static String kind(String type, Protocol protocol) {
        String t = plain(type);
        if (t.startsWith("TIMESTAMP") || t.contains("DATETIME")) {
            return t.contains("TIME ZONE") || t.endsWith("TZ") ? "DATETIME_TZ" : "DATETIME";
        }
        if (t.startsWith("DATE")) {
            return "DATE";
        }
        if (t.startsWith("BOOL") || t.equals("BIT")) {
            return "BOOL";
        }
        if (NUMBER.matcher(t).matches()) {
            return "NUMBER";
        }
        if (t.contains("CHAR")
                || t.contains("TEXT")
                || t.contains("STRING")
                || t.contains("CLOB")) {
            return protocol == Protocol.ORACLE && t.startsWith("N") ? "NTEXT" : "TEXT";
        }
        return t;
    }

    private static TableMeta.@org.jspecify.annotations.Nullable Column column(
            TableMeta table, String name) {
        return table.columns().stream()
                .filter(c -> c.name().equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
    }

    private static void error(List<Issue> out, String message) {
        out.add(Issue.error(TARGET, message));
    }
}

package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.SqlDatasetCheck;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.TableRef;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Helpers for checking, inferring, and safeguarding custom SQL dataset queries. */
public final class SqlDatasets {

    private SqlDatasets() {}

    /**
     * One column inferred from checking a custom SQL query.
     *
     * @param name column label
     * @param dataType database type name
     * @param role inferred semantic role
     * @param suggestedName inferred display name
     */
    public record SqlColumn(String name, String dataType, String role, String suggestedName) {}

    /**
     * Result of checking a custom SQL query before creating or updating a SQL dataset.
     *
     * @param columns validated columns with inferred roles
     * @param rows up to 20 sample rows
     * @param referencedTables synced tables referenced by the SQL
     */
    public record SqlCheckResult(
            List<SqlColumn> columns, List<List<Object>> rows, List<String> referencedTables) {}

    /** Checks a custom SQL query against {@code source} and returns inferred columns and rows. */
    static SqlCheckResult check(
            DataSourceService dataSources,
            SemanticModel model,
            String tenant,
            DataSourceRecord source,
            DataSourceType type,
            String sql) {
        SqlDatasetCheck check = dataSources.checkSql(tenant, source.key(), sql);
        TableMeta meta = toMeta(check);
        FieldInference.Result inferred =
                FieldInference.infer(
                        meta, type, "f", Set.of(), Set.of(), model, List.of(), "sql_preview");
        Map<String, FieldSpec> byCol = new HashMap<>();
        for (FieldSpec f : inferred.fields()) {
            byCol.put(f.column().toLowerCase(Locale.ROOT), f);
        }
        List<SqlColumn> cols =
                check.columns().stream()
                        .map(c -> {
                            FieldSpec f = byCol.get(c.name().toLowerCase(Locale.ROOT));
                            return new SqlColumn(
                                    c.name(),
                                    c.dataType(),
                                    f == null ? "DIMENSION" : f.role().name(),
                                    f == null ? c.name() : f.name());
                        })
                        .toList();
        return new SqlCheckResult(cols, check.rows(), check.referencedTables());
    }

    /** Wraps inspected SQL columns as a synthetic {@link TableMeta} for inference and validation. */
    static TableMeta toMeta(SqlDatasetCheck check) {
        return new TableMeta("", "自定义 SQL", "SQL", null, check.columns());
    }

    /** Resolved base table metadata and reference for dataset creation. */
    record ResolvedBase(TableMeta meta, TableRef ref) {}

    /** Resolves either a physical base table or a custom SQL base query for dataset creation. */
    static ResolvedBase resolveCreateBase(
            DataSourceService dataSources,
            String tenant,
            DataSourceRecord source,
            DataSourceType type,
            ModelingService.CreateRequest req) {
        String sql = req.sql();
        if (sql != null && !sql.isBlank()) {
            SqlDatasetCheck check = dataSources.checkSql(tenant, source.key(), sql);
            return new ResolvedBase(toMeta(check), new TableRef("", "f", check.sql()));
        }
        String tableName = req.table();
        if (tableName == null || tableName.isBlank()) {
            throw invalid("table", "请选择主表");
        }
        TableMeta table = synced(dataSources, tenant, source, tableName);
        if (!SpecValidator.safeTable(table.name(), type)) {
            throw invalid("table", "表名 " + table.name() + " 含有平台暂不支持的字符或大小写");
        }
        return new ResolvedBase(table, new TableRef(table.name(), "f"));
    }

    /** Resolves a synced physical table by name (case-insensitive). */
    static TableMeta synced(
            DataSourceService dataSources, String tenant, DataSourceRecord source, String table) {
        String schema =
                dataSources.tables(tenant, source.key()).stream()
                        .filter(t -> t.name().equalsIgnoreCase(table))
                        .map(TableMeta::schema)
                        .findFirst()
                        .orElseThrow(() ->
                                new BiException(
                                        ErrorCode.NOT_FOUND, "表 " + table + " 不存在，请先同步元数据"));
        return dataSources.table(tenant, source.key(), schema, table);
    }

    /** Returns the base relation's metadata (inspected SQL columns or synced physical table). */
    static TableMeta baseMeta(
            DataSourceService dataSources,
            String tenant,
            DataSourceRecord source,
            DatasetSpec draft) {
        return draft.base().customSql()
                ? Objects.requireNonNull(inspectBase(dataSources, tenant, source, draft))
                : synced(dataSources, tenant, source, draft.base().table());
    }

    /** Checks a join against either a physical base table or a custom SQL base query. */
    static JoinCheck checkJoin(
            DataSourceService dataSources,
            String tenant,
            DataSourceRecord source,
            DatasetSpec draft,
            JoinSpec join) {
        List<String> baseCols = join.keys().stream().map(KeyPair::baseColumn).toList();
        List<String> lookupCols = join.keys().stream().map(KeyPair::lookupColumn).toList();
        String parentAlias = join.parentAlias();
        boolean snowflakeChild =
                parentAlias != null
                        && !parentAlias.isBlank()
                        && !draft.base().alias().equals(parentAlias);
        if (snowflakeChild) {
            String parentTable = draft.tableOf(parentAlias).orElse(draft.base().table());
            return dataSources.checkJoin(
                    tenant, source.key(), parentTable, join.table(), baseCols, lookupCols);
        }
        if (draft.base().customSql()) {
            return dataSources.checkJoinSql(
                    tenant,
                    source.key(),
                    Objects.requireNonNull(draft.base().sql()),
                    join.table(),
                    baseCols,
                    lookupCols);
        }
        return dataSources.checkJoin(
                tenant, source.key(), draft.base().table(), join.table(), baseCols, lookupCols);
    }

    /** Inspects a SQL base for validation, recording any SQL error as a blocking issue. */
    static @Nullable TableMeta inspectForValidation(
            DataSourceService dataSources,
            String tenant,
            DataSourceRecord source,
            DatasetSpec draft,
            List<Issue> issues) {
        if (!draft.base().customSql()) {
            return null;
        }
        try {
            return inspectBase(dataSources, tenant, source, draft);
        } catch (BiException e) {
            issues.add(Issue.error("dataset", "自定义 SQL 检查失败：" + e.getMessage()));
            return null;
        }
    }

    /** Verifies that an unsaved draft kept its data source and base compatibility. */
    static void checkSourceCompatible(DatasetSpec stored, DatasetSpec draft) {
        if (!stored.dataSource().equals(draft.dataSource())) {
            throw invalid("base", "数据集的数据源和主表不能修改");
        }
        if (stored.base().customSql()) {
            if (!draft.base().customSql() || !stored.base().alias().equals(draft.base().alias())) {
                throw invalid("base", "SQL 数据集的主表类型和别名不能修改");
            }
        } else if (!stored.base().sameSource(draft.base())) {
            throw invalid("base", "数据集的数据源和主表不能修改");
        }
    }

    /** Inspects a SQL dataset's base query, or returns null for physical-table datasets. */
    static @Nullable TableMeta inspectBase(
            DataSourceService dataSources,
            String tenant,
            DataSourceRecord source,
            DatasetSpec draft) {
        if (!draft.base().customSql()) {
            return null;
        }
        return toMeta(
                dataSources.checkSql(
                        tenant, source.key(), Objects.requireNonNull(draft.base().sql())));
    }

    /** Validates that saving a draft respects base-table immutability and SQL column preservation. */
    static void checkBaseOnSave(
            DataSourceService dataSources,
            String tenant,
            DatasetRecord current,
            DatasetSpec draft) {
        DatasetSpec cur = current.draft();
        if (!draft.key().equals(current.key()) || !draft.dataSource().equals(cur.dataSource())) {
            throw invalid("base", "数据集的标识、数据源和主表创建后不能修改；需要换主表请新建数据集");
        }
        if (cur.base().customSql()) {
            if (!draft.base().customSql() || !draft.base().alias().equals(cur.base().alias())) {
                throw invalid("base", "SQL 数据集不能改为物理表主表或修改主表别名");
            }
            if (!Objects.equals(draft.base().sql(), cur.base().sql())) {
                DataSourceRecord source = dataSources.get(tenant, cur.dataSource());
                SqlDatasets.modelable(source);
                SqlDatasetCheck check =
                        dataSources.checkSql(
                                tenant, source.key(), Objects.requireNonNull(draft.base().sql()));
                verifyColumnsStillPresent(draft, current.published(), check);
            }
        } else if (!draft.base().sameSource(cur.base())) {
            throw invalid("base", "数据集的标识、数据源和主表创建后不能修改；需要换主表请新建数据集");
        }
    }

    private static void verifyColumnsStillPresent(
            DatasetSpec draft, @Nullable DatasetSpec published, SqlDatasetCheck check) {
        Set<String> available = new HashSet<>();
        for (TableMeta.Column c : check.columns()) {
            available.add(c.name().toLowerCase(Locale.ROOT));
        }
        List<String> missing = new ArrayList<>();
        for (FieldSpec f : draft.fields()) {
            if (!f.calculated()
                    && f.alias().equals(draft.base().alias())
                    && !available.contains(f.column().toLowerCase(Locale.ROOT))) {
                missing.add("字段「" + f.name() + "（" + f.column() + "）」");
            }
        }
        for (JoinSpec j : draft.joins()) {
            for (KeyPair k : j.keys()) {
                if (!available.contains(k.baseColumn().toLowerCase(Locale.ROOT))) {
                    missing.add("关联 " + j.table() + " 的主表键「" + k.baseColumn() + "」");
                }
            }
        }
        if (published != null) {
            for (FieldSpec pf : published.fields()) {
                if (!pf.calculated()
                        && pf.alias().equals(published.base().alias())
                        && SpecCompiler.usedByMetrics(published, pf.key())
                        && !available.contains(pf.column().toLowerCase(Locale.ROOT))) {
                    missing.add("已发布指标使用的列「" + pf.column() + "」");
                }
            }
        }
        if (!missing.isEmpty()) {
            throw invalid("sql", "修改后的 SQL 缺少正在使用的列，无法保存：" + String.join("、", missing));
        }
    }

    private static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    /** 能建模的数据源类型；连接失败或不支持的数据源会说明原因。 */
    static DataSourceType modelable(DataSourceRecord source) {
        DataSourceType type = source.type();
        try {
            SpecCompiler.dialect(type);
        } catch (IllegalArgumentException e) {
            throw new BiException(ErrorCode.INVALID_REQUEST, type.label() + " 数据源暂不支持建模");
        }
        if (source.status() == DataSourceRecord.Status.FAILED) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "数据源 " + source.name() + " 最近一次连接测试失败，请先修复连接");
        }
        return type;
    }
}
